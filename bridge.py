#!/usr/bin/env python3
"""
Sonos Radio Bridge
==================

Ältere Sonos-Lautsprecher (S1, z. B. Play:5 Gen 1) können viele moderne
HTTPS-Radiostreams nicht mehr abspielen, weil ihre eingebaute TLS-/Zertifikats-
Unterstützung veraltet ist. Diese Bridge läuft im Heimnetz, holt den
HTTPS-Stream ab und reicht ihn als einfaches HTTP an die Sonos weiter.

Zusätzlich gibt es eine kleine Web-Oberfläche (Handy-tauglich), um Sender zu
suchen (radio-browser.info), Favoriten zu speichern und direkt auf einem
Sonos-Lautsprecher abzuspielen.

Abhängigkeiten: Python 3.8+, `soco`, optional `certifi`, optional `ffmpeg`
(nur für HLS-Streams / Transcoding).
"""

import hashlib
import json
import logging
import os
import re
import shutil
import socket
import ssl
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

try:
    import certifi

    SSL_CTX = ssl.create_default_context(cafile=certifi.where())
except ImportError:  # pragma: no cover
    SSL_CTX = ssl.create_default_context()

try:
    import soco
except ImportError:  # pragma: no cover
    soco = None

# --------------------------------------------------------------------------
# Konfiguration (über Umgebungsvariablen)
# --------------------------------------------------------------------------
PORT = int(os.environ.get("PORT", "8080"))
DATA_DIR = Path(os.environ.get("DATA_DIR", Path(__file__).parent / "data"))
# Feste IP, unter der die Sonos die Bridge erreicht (sonst automatisch).
PUBLIC_HOST = os.environ.get("PUBLIC_HOST", "").strip()
# Kommagetrennte Lautsprecher-IPs, falls die automatische Suche nicht klappt.
SONOS_IPS = [ip.strip() for ip in os.environ.get("SONOS_IPS", "").split(",") if ip.strip()]
# auto  = durchreichen, nur HLS/Fehlerfälle über ffmpeg
# always = immer nach MP3 umwandeln (maximale Kompatibilität)
# never  = niemals ffmpeg verwenden
TRANSCODE = os.environ.get("TRANSCODE", "auto").lower()
BITRATE = os.environ.get("BITRATE", "192k")

UA = "SonosRadioBridge/1.0"
STATIC_DIR = Path(__file__).parent / "static"
RB_SERVERS = [
    "https://de1.api.radio-browser.info",
    "https://fi1.api.radio-browser.info",
    "https://de2.api.radio-browser.info",
    "https://all.api.radio-browser.info",
]
PLAYLIST_TYPES = {
    "audio/x-scpls",
    "audio/scpls",
    "audio/x-mpegurl",
    "audio/mpegurl",
    "application/x-mpegurl",
    "application/vnd.apple.mpegurl",
    "application/pls+xml",
}

logging.basicConfig(
    level=os.environ.get("LOG_LEVEL", "INFO"),
    format="%(asctime)s %(levelname)s %(message)s",
)
log = logging.getLogger("bridge")


# --------------------------------------------------------------------------
# Senderspeicher
# --------------------------------------------------------------------------
class Store:
    """Speichert Sender (Favoriten + zuletzt gespielt) in einer JSON-Datei."""

    def __init__(self, path: Path):
        self.path = path
        self.lock = threading.Lock()
        self.stations = {}
        if path.exists():
            try:
                self.stations = json.loads(path.read_text("utf-8")).get("stations", {})
            except Exception as exc:  # pragma: no cover
                log.warning("Konnte %s nicht lesen: %s", path, exc)

    def _save(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps({"stations": self.stations}, indent=2, ensure_ascii=False), "utf-8")
        tmp.replace(self.path)

    @staticmethod
    def make_id(url: str) -> str:
        return hashlib.sha1(url.encode("utf-8")).hexdigest()[:10]

    def _next_order(self):
        orders = [s.get("order", 0) for s in self.stations.values() if s.get("favorite")]
        return (max(orders) + 1) if orders else 0

    def add(self, name, url, favicon="", favorite=False):
        sid = self.make_id(url)
        with self.lock:
            st = self.stations.get(sid, {})
            if favorite and not st.get("favorite"):
                st["order"] = self._next_order()
            st.update(
                id=sid,
                name=name or st.get("name") or url,
                url=url,
                favicon=favicon or st.get("favicon", ""),
                favorite=bool(favorite or st.get("favorite")),
                last_played=st.get("last_played", 0),
            )
            self.stations[sid] = st
            self._save()
            return dict(st)

    def get(self, sid):
        with self.lock:
            st = self.stations.get(sid)
            return dict(st) if st else None

    def touch(self, sid):
        with self.lock:
            if sid in self.stations:
                self.stations[sid]["last_played"] = int(time.time())
                self._save()

    def update(self, sid, **fields):
        with self.lock:
            if sid not in self.stations:
                return None
            if fields.get("favorite") and not self.stations[sid].get("favorite"):
                fields["order"] = self._next_order()
            self.stations[sid].update(fields)
            self._save()
            return dict(self.stations[sid])

    def reorder(self, ids):
        with self.lock:
            for i, sid in enumerate(ids):
                if sid in self.stations:
                    self.stations[sid]["order"] = i
            self._save()

    def delete(self, sid):
        with self.lock:
            if self.stations.pop(sid, None) is not None:
                self._save()
                return True
            return False

    def listing(self):
        with self.lock:
            items = [dict(s) for s in self.stations.values()]
        favs = sorted(
            (s for s in items if s.get("favorite")),
            key=lambda s: (s.get("order", 9999), s["name"].lower()),
        )
        recent = sorted(
            (s for s in items if not s.get("favorite") and s.get("last_played")),
            key=lambda s: -s["last_played"],
        )[:15]
        return {"favorites": favs, "recent": recent}


STORE = Store(DATA_DIR / "stations.json")
SETTINGS_FILE = DATA_DIR / "settings.json"


def load_settings():
    try:
        return json.loads(SETTINGS_FILE.read_text("utf-8"))
    except Exception:
        return {}


def save_settings(data):
    SETTINGS_FILE.parent.mkdir(parents=True, exist_ok=True)
    SETTINGS_FILE.write_text(json.dumps(data, indent=2), "utf-8")

# Beim allerersten Start vorbelegte Sender (Region über WDR2_REGION änderbar:
# rheinland, ruhrgebiet, muensterland, ostwestfalen, suedwestfalen,
# bergischesland, aachenundregion)
WDR2_REGION = os.environ.get("WDR2_REGION", "suedwestfalen").strip().lower() or "suedwestfalen"
DEFAULT_STATIONS = [
    ("WDR 2", f"http://wdr-wdr2-{WDR2_REGION}.icecast.wdr.de/wdr/wdr2/{WDR2_REGION}/mp3/128/stream.mp3"),
    ("Klassik Radio", "http://stream.klassikradio.de/live/mp3-192/stream.klassikradio.de"),
]


def seed_defaults():
    if (DATA_DIR / "stations.json").exists():
        return
    for name, url in DEFAULT_STATIONS:
        STORE.add(name, url, favorite=True)
    log.info("Standardsender angelegt (WDR 2 %s, Klassik Radio)", WDR2_REGION)


# --------------------------------------------------------------------------
# Upstream-Stream öffnen (HTTPS, Redirects, Playlists)
# --------------------------------------------------------------------------
class HLSStream(Exception):
    """Stream ist HLS (m3u8) – muss über ffmpeg umgewandelt werden."""


def open_upstream(url, want_meta=False, depth=0):
    if depth > 4:
        raise ValueError("Zu viele verschachtelte Playlists")
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": UA,
            "Accept": "*/*",
            "Icy-MetaData": "1" if want_meta else "0",
        },
    )
    resp = urllib.request.urlopen(req, context=SSL_CTX, timeout=15)
    ctype = (resp.headers.get("Content-Type") or "").split(";")[0].strip().lower()
    path = urllib.parse.urlparse(resp.geturl()).path.lower()
    if ctype in PLAYLIST_TYPES or path.endswith((".pls", ".m3u", ".m3u8")):
        body = resp.read(256 * 1024).decode("utf-8", "replace")
        resp.close()
        if "#EXT-X-" in body:
            raise HLSStream(url)
        urls = re.findall(r"(?im)^\s*(?:File\d+\s*=\s*)?(https?://\S+)", body)
        if not urls:
            raise ValueError("Playlist enthält keine Stream-URL")
        target = urllib.parse.urljoin(resp.geturl(), urls[0])
        log.info("Playlist aufgelöst: %s -> %s", url, target)
        return open_upstream(target, want_meta, depth + 1)
    return resp


# --------------------------------------------------------------------------
# Sonos
# --------------------------------------------------------------------------
_speaker_cache = {"ts": 0, "list": []}
_speaker_lock = threading.Lock()


def discover_speakers(refresh=False):
    if soco is None:
        return []
    with _speaker_lock:
        if not refresh and time.time() - _speaker_cache["ts"] < 120 and _speaker_cache["list"]:
            return _speaker_cache["list"]
        found = set()
        try:
            found |= set(soco.discover(timeout=4) or [])
        except Exception as exc:
            log.warning("Sonos-Suche fehlgeschlagen: %s", exc)
        manual = [ip.strip() for ip in load_settings().get("sonos_ip", "").split(",") if ip.strip()]
        for ip in SONOS_IPS + manual:
            found.add(soco.SoCo(ip))
        result = []
        for sp in found:
            try:
                coord = sp.group.coordinator if sp.group else sp
                result.append(
                    {
                        "name": sp.player_name,
                        "ip": sp.ip_address,
                        "is_coordinator": coord.ip_address == sp.ip_address,
                        "coordinator_ip": coord.ip_address,
                        "group": sp.group.label if sp.group else sp.player_name,
                    }
                )
            except Exception as exc:
                log.warning("Lautsprecher %s nicht erreichbar: %s", getattr(sp, "ip_address", "?"), exc)
        result.sort(key=lambda s: s["name"].lower())
        _speaker_cache.update(ts=time.time(), list=result)
        return result


def get_coordinator(ip):
    sp = soco.SoCo(ip)
    try:
        return sp.group.coordinator or sp
    except Exception:
        return sp


def local_ip_for(target_ip):
    """Ermittelt die eigene IP, über die `target_ip` erreicht wird."""
    if PUBLIC_HOST:
        return PUBLIC_HOST
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((target_ip, 1400))
        return s.getsockname()[0]
    finally:
        s.close()


def stream_url(host, sid):
    return f"http://{host}:{PORT}/stream/{sid}.mp3"


# --------------------------------------------------------------------------
# Senderverzeichnis (radio-browser.info)
# --------------------------------------------------------------------------
def search_stations(query, country=""):
    params = {
        "name": query,
        "limit": "60",
        "hidebroken": "true",
        "order": "clickcount",
        "reverse": "true",
    }
    if country:
        params["countrycode"] = country
    qs = urllib.parse.urlencode(params)
    last_err = None
    for base in RB_SERVERS:
        try:
            req = urllib.request.Request(f"{base}/json/stations/search?{qs}", headers={"User-Agent": UA})
            with urllib.request.urlopen(req, context=SSL_CTX, timeout=8) as r:
                data = json.loads(r.read().decode("utf-8"))
            out, seen = [], set()
            for s in data:
                url = (s.get("url_resolved") or s.get("url") or "").strip()
                if not url or url in seen:
                    continue
                seen.add(url)
                out.append(
                    {
                        "name": (s.get("name") or "").strip(),
                        "url": url,
                        "favicon": s.get("favicon") or "",
                        "country": s.get("countrycode") or "",
                        "codec": s.get("codec") or "",
                        "bitrate": s.get("bitrate") or 0,
                        "tags": s.get("tags") or "",
                        "https": url.lower().startswith("https://"),
                    }
                )
            return out
        except Exception as exc:
            last_err = exc
            log.warning("radio-browser %s: %s", base, exc)
    raise RuntimeError(f"Senderverzeichnis nicht erreichbar: {last_err}")


# --------------------------------------------------------------------------
# HTTP-Server
# --------------------------------------------------------------------------
class Handler(BaseHTTPRequestHandler):
    # HTTP/1.0: kein Chunked-Encoding, Verbindung endet mit dem Stream –
    # genau so, wie klassische Internetradio-Server es machen.
    protocol_version = "HTTP/1.0"
    server_version = "SonosRadioBridge/1.0"

    def log_message(self, fmt, *args):
        log.debug("%s - %s", self.address_string(), fmt % args)

    # ---------- Hilfsfunktionen ----------
    def send_json(self, obj, status=200):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def read_json(self):
        length = int(self.headers.get("Content-Length") or 0)
        if not length:
            return {}
        return json.loads(self.rfile.read(length).decode("utf-8"))

    def query(self):
        return {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).items()}

    def route(self):
        return urllib.parse.urlparse(self.path).path

    def host_for_links(self):
        if PUBLIC_HOST:
            return PUBLIC_HOST
        host = (self.headers.get("Host") or "").rsplit(":", 1)[0].strip("[]")
        if host and host not in ("localhost", "127.0.0.1"):
            return host
        # Seite wurde auf dem Bridge-Gerät selbst geöffnet: eigene WLAN-IP ermitteln
        # (UDP-"connect" sendet keine Daten, wählt nur die passende Schnittstelle)
        try:
            return local_ip_for(SONOS_IPS[0] if SONOS_IPS else "192.168.0.1")
        except Exception:
            return "127.0.0.1"

    # ---------- GET ----------
    def do_HEAD(self):
        m = re.fullmatch(r"/stream/([0-9a-f]+)(?:\.\w+)?", self.route())
        if m and STORE.get(m.group(1)):
            self.send_response(200)
            self.send_header("Content-Type", "audio/mpeg")
            self.end_headers()
        else:
            self.send_response(404)
            self.end_headers()

    def do_GET(self):
        path = self.route()
        try:
            m = re.fullmatch(r"/stream/([0-9a-f]+)(?:\.\w+)?", path)
            if m:
                return self.handle_stream(m.group(1))
            if path in ("/", "/index.html"):
                return self.serve_static("index.html")
            if path in ("/kueche", "/kueche.html"):
                return self.serve_static("kueche.html")
            if path == "/api/speakers":
                return self.send_json(discover_speakers(refresh=self.query().get("refresh") == "1"))
            if path == "/api/stations":
                data = STORE.listing()
                host = self.host_for_links()
                for group in data.values():
                    for s in group:
                        s["bridge_url"] = stream_url(host, s["id"])
                return self.send_json(data)
            if path == "/api/search":
                q = self.query()
                if not q.get("q", "").strip():
                    return self.send_json([])
                return self.send_json(search_stations(q["q"].strip(), q.get("country", "")))
            if path == "/api/status":
                return self.handle_status(self.query().get("ip", ""))
            if path == "/api/settings":
                return self.send_json({"sonos_ip": load_settings().get("sonos_ip", "")})
            return self.send_json({"error": "Nicht gefunden"}, 404)
        except (BrokenPipeError, ConnectionResetError):
            pass
        except Exception as exc:
            log.exception("Fehler bei GET %s", path)
            self.safe_error(exc)

    # ---------- POST / DELETE ----------
    def do_POST(self):
        path = self.route()
        try:
            body = self.read_json()
            if path == "/api/stations":
                url = (body.get("url") or "").strip()
                if not re.match(r"^https?://", url, re.I):
                    return self.send_json({"error": "Bitte eine gültige http(s)-URL angeben"}, 400)
                st = STORE.add(body.get("name", "").strip(), url, body.get("favicon", ""), favorite=True)
                return self.send_json(st)
            if path == "/api/stations/order":
                STORE.reorder([str(i) for i in body.get("ids", [])])
                return self.send_json({"ok": True})
            m = re.fullmatch(r"/api/stations/([0-9a-f]+)", path)
            if m:
                fields = {}
                if "favorite" in body:
                    fields["favorite"] = bool(body["favorite"])
                if body.get("name"):
                    fields["name"] = str(body["name"]).strip()
                st = STORE.update(m.group(1), **fields)
                return self.send_json(st or {"error": "Unbekannter Sender"}, 200 if st else 404)
            if path == "/api/play":
                return self.handle_play(body)
            if path == "/api/settings":
                data = load_settings()
                data["sonos_ip"] = str(body.get("sonos_ip", "")).strip()
                save_settings(data)
                _speaker_cache["ts"] = 0
                return self.send_json({"ok": True})
            if path == "/api/stop":
                get_coordinator(body["ip"]).stop()
                return self.send_json({"ok": True})
            if path == "/api/pause":
                get_coordinator(body["ip"]).pause()
                return self.send_json({"ok": True})
            if path == "/api/resume":
                get_coordinator(body["ip"]).play()
                return self.send_json({"ok": True})
            if path == "/api/volume":
                sp = soco.SoCo(body["ip"])
                vol = max(0, min(100, int(body["volume"])))
                try:
                    if sp.group and len(sp.group.members) > 1:
                        sp.group.volume = vol
                    else:
                        sp.volume = vol
                except Exception:
                    sp.volume = vol
                return self.send_json({"ok": True, "volume": vol})
            return self.send_json({"error": "Nicht gefunden"}, 404)
        except Exception as exc:
            log.exception("Fehler bei POST %s", path)
            self.safe_error(exc)

    def do_DELETE(self):
        m = re.fullmatch(r"/api/stations/([0-9a-f]+)", self.route())
        if m and STORE.delete(m.group(1)):
            return self.send_json({"ok": True})
        return self.send_json({"error": "Unbekannter Sender"}, 404)

    def safe_error(self, exc):
        try:
            self.send_json({"error": str(exc)}, 500)
        except Exception:
            pass

    # ---------- Statische Dateien ----------
    def serve_static(self, name):
        f = STATIC_DIR / name
        body = f.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    # ---------- Sonos-Steuerung ----------
    def handle_play(self, body):
        if soco is None:
            return self.send_json({"error": "Python-Paket 'soco' fehlt"}, 500)
        ip = body.get("ip")
        if not ip:
            return self.send_json({"error": "Kein Lautsprecher gewählt"}, 400)
        if body.get("id"):
            st = STORE.get(body["id"])
            if not st:
                return self.send_json({"error": "Unbekannter Sender"}, 404)
        else:
            st = STORE.add(body.get("name", ""), body["url"], body.get("favicon", ""))
        coord = get_coordinator(ip)
        host = local_ip_for(coord.ip_address)
        uri = stream_url(host, st["id"])
        log.info("Spiele '%s' auf %s (%s) -> %s", st["name"], coord.player_name, coord.ip_address, uri)
        # force_radio=True => x-rincon-mp3radio://, Sonos behandelt es als Radiostream
        coord.play_uri(uri, title=st["name"], force_radio=True)
        STORE.touch(st["id"])
        return self.send_json({"ok": True, "station": st, "uri": uri})

    def handle_status(self, ip):
        if not ip or soco is None:
            return self.send_json({})
        sp = soco.SoCo(ip)
        coord = get_coordinator(ip)
        info = coord.get_current_transport_info()
        media = coord.get_current_media_info()
        track = coord.get_current_track_info()
        stream_title = track.get("title") or ""
        if stream_title.startswith("x-rincon") or stream_title.startswith("http"):
            stream_title = ""
        return self.send_json(
            {
                "state": info.get("current_transport_state"),
                "station": media.get("channel") or "",
                "title": stream_title,
                "artist": track.get("artist") or "",
                "volume": sp.volume,
            }
        )

    # ---------- Der eigentliche Stream-Proxy ----------
    def handle_stream(self, sid):
        st = STORE.get(sid)
        if not st:
            self.send_response(404)
            self.end_headers()
            return
        url = st["url"]
        want_meta = self.headers.get("Icy-MetaData") == "1"
        log.info("Stream-Anfrage von %s für '%s'", self.client_address[0], st["name"])

        if TRANSCODE != "always":
            try:
                resp = open_upstream(url, want_meta)
                return self.pipe_passthrough(resp, st)
            except HLSStream:
                log.info("'%s' ist HLS – wandle über ffmpeg um", st["name"])
            except (BrokenPipeError, ConnectionResetError):
                return
            except Exception as exc:
                log.warning("Direktes Durchreichen von '%s' fehlgeschlagen: %s", st["name"], exc)
                if TRANSCODE == "never":
                    self.send_response(502)
                    self.end_headers()
                    return
        self.pipe_ffmpeg(url, st)

    def pipe_passthrough(self, resp, st):
        try:
            self.send_response(200)
            ctype = resp.headers.get("Content-Type") or "audio/mpeg"
            if ctype.split(";")[0].strip().lower() in ("application/octet-stream", "text/plain", ""):
                ctype = "audio/mpeg"
            self.send_header("Content-Type", ctype)
            for key, value in resp.headers.items():
                if key.lower().startswith("icy-"):
                    self.send_header(key, value)
            if not resp.headers.get("icy-name"):
                self.send_header("icy-name", st["name"])
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            while True:
                chunk = resp.read1(16384)
                if not chunk:
                    break
                self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError, socket.timeout):
            pass
        finally:
            resp.close()
            log.info("Stream '%s' beendet", st["name"])

    def pipe_ffmpeg(self, url, st):
        ffmpeg = shutil.which("ffmpeg")
        if not ffmpeg:
            log.error("ffmpeg nicht installiert – '%s' kann nicht umgewandelt werden", st["name"])
            self.send_response(502)
            self.end_headers()
            return
        cmd = [
            ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error",
            "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5",
            "-user_agent", UA,
            "-i", url,
            "-vn", "-c:a", "libmp3lame", "-b:a", BITRATE, "-ar", "44100", "-ac", "2",
            "-f", "mp3", "pipe:1",
        ]
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            self.send_response(200)
            self.send_header("Content-Type", "audio/mpeg")
            self.send_header("icy-name", st["name"])
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            while True:
                chunk = proc.stdout.read1(16384) if hasattr(proc.stdout, "read1") else proc.stdout.read(16384)
                if not chunk:
                    break
                self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            proc.kill()
            err = proc.stderr.read().decode("utf-8", "replace").strip()
            proc.wait()
            if err:
                log.warning("ffmpeg: %s", err[-500:])
            log.info("Umgewandelter Stream '%s' beendet", st["name"])


def main():
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    seed_defaults()
    server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    server.daemon_threads = True
    log.info("Sonos Radio Bridge läuft auf Port %s (Transcoding: %s)", PORT, TRANSCODE)
    if soco is None:
        log.warning("Python-Paket 'soco' fehlt – Lautsprechersteuerung deaktiviert")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
