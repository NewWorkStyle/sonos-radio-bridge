# 📻 Sonos Radio Bridge

Damit spielen alte Sonos-Lautsprecher (S1, z. B. **Play:5 der 1. Generation**) wieder alle Radiosender, auch die, die nur noch über HTTPS senden.

## Warum manche Sender nicht mehr laufen

Viele Sender haben ihre Streams von `http://` auf `https://` (verschlüsselt) umgestellt. Die alten Sonos-Geräte haben veraltete Verschlüsselungs-Software und veraltete Zertifikate fest eingebaut, und Sonos aktualisiert diese Geräte nicht mehr. Deshalb gilt:

- **HTTP-Sender** laufen weiterhin.
- **HTTPS-Sender** bleiben stumm oder zeigen einen Fehler.

Ein Fehler in der App ist das nicht. Die Lautsprecher selbst sind zu alt, deshalb bringt ein Umbau der App nichts.

## Die Lösung

Ein kleines Gerät im WLAN, zum Beispiel ein **altes Android-Handy**, holt den verschlüsselten Stream ab und reicht ihn als einfaches HTTP an die Sonos weiter:

```
Radiosender ──HTTPS──▶ altes Handy (Bridge) ──HTTP──▶ Sonos Play:5
```

Ihr bedient das Ganze auf zwei Arten:

1. **Wie gewohnt mit der alten Sonos-App:** Ihr tragt jeden Sender einmalig über die Bridge-Adresse als „Eigener Radiosender“ ein. Danach erscheint er ganz normal in der Sonos-App.
2. **Über die Web-Oberfläche der Bridge:** Sie läuft im Browser auf jedem Gerät im WLAN (iPad, Handy, Laptop). Dort könnt ihr Sender suchen, Favoriten speichern, abspielen und die Lautstärke regeln.

---

## Welches Gerät?

| Gerät | Als Bridge geeignet? | Als Fernbedienung? |
|---|---|---|
| Altes **Android-Handy/Tablet** (ab Android 7) | ✅ ja, empfohlen | ✅ |
| Altes **iPad / iPhone** | ❌ iOS legt Hintergrund-Apps schlafen | ✅ (Browser) |
| Sehr altes Android (unter 7) | ❌ Termux läuft dort nicht | ✅ (Browser) |
| Raspberry Pi Zero 2 W (ca. 20 €, ca. 1 Watt) | ✅ zuverlässigste Variante | – |

Das Handy muss **dauerhaft am Ladekabel** hängen und im WLAN bleiben.

---

## ⭐ Einfachste Variante: die Küchenradio-App

Für Android ab Version 7. Kein Termux, keine Befehle.

1. **App-Datei herunterladen:** Auf dem Android-Handy im Browser diesen Link öffnen:
   **https://github.com/NewWorkStyle/sonos-radio-bridge/releases/download/kuechenradio-latest/Kuechenradio.apk**
   (oder auf GitHub unter *Releases → „Küchenradio – neueste Version“* die Datei `Kuechenradio.apk` antippen)
2. **Installieren:** Die heruntergeladene Datei öffnen. Android fragt, ob der Browser Apps installieren darf: **Einstellungen → Erlauben**, dann zurück und **Installieren**.
   Falls „Play Protect“ warnt: **„Trotzdem installieren“**. Die App stammt eben nicht aus dem Play Store.
3. **App „Küchenradio“ öffnen.** Sie startet den Radio-Übersetzer und zeigt die Küchen-Ansicht.
   Findet sie die Sonos nicht automatisch: oben auf **„Sonos-IP eingeben“** tippen. Die IP steht in der Sonos-App unter *Einstellungen → System → Über mein Sonos-System*.
4. **Damit es dauerhaft läuft (Samsung):**
   - *Einstellungen → Akku → Hintergrundnutzungsbeschränkungen → „Nie in Standby versetzte Apps“* → **Küchenradio** hinzufügen
   - *Einstellungen → Apps → Küchenradio → Akku* → **„Nicht eingeschränkt“**
   - Ladekabel dran lassen

Nach einem Neustart des Handys startet der Übersetzer automatisch. Für die Küchen-Ansicht einfach die App antippen.
**Updates:** Neue `Kuechenradio.apk` genauso installieren. Gespeicherte Sender bleiben erhalten.

Hinweis: Die App wandelt keine HLS-Streams (`.m3u8`) um. Das betrifft nur wenige Sender, WDR 2 und Klassik Radio nicht.

---

## Alternative: Einrichtung mit Termux

### 1. Apps installieren
Installiere aus **F-Droid** (https://f-droid.org), nicht aus dem Play Store, denn die Play-Store-Version ist veraltet:
- **Termux**
- **Termux:Boot** (startet die Bridge automatisch nach einem Neustart)
- **Termux:API**

Öffne Termux:Boot einmal kurz, damit Android es aktiviert.

### 2. Android-Einstellungen (wichtig!)
- **Akku-Optimierung für Termux ausschalten:** Einstellungen → Apps → Termux → Akku → „Nicht optimieren“ bzw. „Uneingeschränkt“.
- **WLAN im Ruhezustand eingeschaltet lassen**, falls das Gerät diese Option anbietet.
- Am besten eine **feste IP-Adresse** im Router vergeben (z. B. FRITZ!Box: Heimnetz → Netzwerk → Gerät bearbeiten → „Immer die gleiche IPv4-Adresse zuweisen“), und zwar für **das Handy und die Sonos**.

### 3. Bridge installieren (ein Befehl)
Am einfachsten öffnest du diese Anleitung **auf dem Handy selbst** im Browser. Dann kopierst du den Befehl und fügst ihn in Termux ein: lange auf den Bildschirm drücken, dann „Einfügen“ (Paste).

```bash
curl -fsSL https://raw.githubusercontent.com/NewWorkStyle/sonos-radio-bridge/main/install.sh | bash
```

Der Installer lädt alles herunter, installiert Python und ffmpeg (dauert einige Minuten) und fragt nach der **IP-Adresse der Sonos**. Die findest du in der Sonos-App unter *Einstellungen → System → Über mein Sonos-System*. Danach startet die Bridge und öffnet die Küchen-Ansicht.

Später lässt sich der Installer **genauso für Updates** aufrufen. Gespeicherte Sender und Einstellungen bleiben dabei erhalten.

Danach **Termux:Boot einmal öffnen**, damit die Bridge nach einem Neustart automatisch startet.

<details><summary>Manuelle Installation (falls der Installer nicht klappt)</summary>

```bash
pkg install -y git
```

```bash
git clone https://github.com/NewWorkStyle/sonos-radio-bridge ~/sonos-radio-bridge
```

```bash
bash ~/sonos-radio-bridge/termux-setup.sh
```

Dann die Sonos-IP in `~/sonos-radio-bridge/config.env` bei `SONOS_IPS=` eintragen (`nano ~/sonos-radio-bridge/config.env`, speichern mit Strg+O, Enter, Strg+X) und starten:

```bash
~/sonos-radio-bridge/start.sh
```
</details>

### 4. Bei Problemen
- **„Sonos nicht gefunden“:** IP-Adresse in `~/sonos-radio-bridge/config.env` prüfen. Danach das Handy neu starten oder den Installer erneut aufrufen.
- **Ein Sender spielt nicht:** In `config.env` `TRANSCODE=always` setzen. Dann wandelt das Handy jeden Sender in MP3 um.
- **Protokoll ansehen:** `tail -50 ~/sonos-radio-bridge/bridge.log`

### 5. Das Küchen-Handy einrichten
Das Handy ist gleichzeitig Bridge und Fernbedienung. Nach dem Einschalten öffnet es automatisch die **Küchen-Ansicht** (`http://localhost:8080/kueche`):

- große Knöpfe für **WDR 2** und **Klassik Radio** (beide schon vorbelegt)
- **Lauter / Leiser** und **Ausschalten**
- Uhrzeit und Datum, und die Anzeige, was gerade läuft

Damit es in der Küche angenehm bleibt:
- **WDR-2-Region** in `config.env` einstellen (`WDR2_REGION=…`), am besten **vor dem ersten Start**. Später eingestellt, betrifft die Änderung nur neue Sender. Dann den alten WDR-2-Favoriten über „Mehr Sender“ entfernen und `data/stations.json` löschen, damit die Bridge die Standardsender neu anlegt.
- **Bildschirm an lassen:** Die Seite hält den Bildschirm selbst wach. Noch zuverlässiger ist *Einstellungen → Entwickleroptionen → „Wach bleiben“* (der Bildschirm geht beim Laden nie aus). Die Entwickleroptionen schaltest du frei, indem du unter *Telefoninfo* 7× auf „Build-Nummer“ tippst.
- **Helligkeit** niedrig stellen und Benachrichtigungen bzw. „Nicht stören“ aktivieren.
- Im Browser-Menü **„Zum Startbildschirm hinzufügen“** wählen. Dann öffnet sich die Ansicht als Vollbild ohne Adresszeile.
- Ein günstiger **Handyständer** neben der Steckdose, fertig ist das Küchenradio.

### 6. Weitere Sender hinzufügen
Direkt in der Küchen-Ansicht auf die Kachel **„＋ Sender hinzufügen“** tippen:
- Sendernamen eintippen oder einen **Vorschlag** antippen (z. B. 1LIVE, WDR 4, Radio MK, Radio Sauerland, Deutschlandfunk).
- Mit **▶** probehören. Der Sender läuft dann sofort auf der Sonos.
- Mit **＋ Speichern** erscheint er als großer Knopf auf dem Startbildschirm.
- Fehlt ein Sender in der Suche, kannst du unten die **Stream-Adresse** von der Website des Senders einfügen.

Mit **„✏️ Sender bearbeiten“** lassen sich die Knöpfe mit ◀ ▶ umsortieren und mit 🗑 entfernen. Alles wird dauerhaft auf dem Handy gespeichert (`data/stations.json`) und bleibt auch nach einem Neustart erhalten.

Die Sendersuche nutzt das freie Verzeichnis radio-browser.info mit über 50.000 Sendern. **Apple Music bzw. iTunes** geht damit nicht: Diese Musik ist kopiergeschützt und lässt sich nicht weiterleiten. Wer ein Abo hat, kann Apple Music direkt in der Sonos-App als Musikdienst hinzufügen.

Von anderen Geräten im WLAN (z. B. iPad) geht es auch: `http://<IP-des-Handys>:8080` bzw. `…:8080/kueche`.

---

## Sender in die alte Sonos-App eintragen

1. Sender in der Web-Oberfläche suchen und mit ☆ zu den Favoriten hinzufügen.
2. Beim Favoriten auf **⋯** tippen und dann auf **„Adresse für die alte Sonos-App kopieren“**. Die Adresse sieht etwa so aus: `http://192.168.178.40:8080/stream/3fa9c01b2e.mp3`
3. In der alten Sonos-App (S1): **Durchsuchen → TuneIn → Meine Radiosender → ⋯ → „Neuen Radiosender hinzufügen“**. Dort die Adresse und einen Namen eintragen.

Der Sender steht dann dauerhaft in der Sonos-App, und die Bridge erledigt im Hintergrund die HTTPS-Übersetzung.

---

## Plan B ganz ohne Zusatzgerät

Viele Sender bieten ihren Stream **zusätzlich noch als `http://`** an, zum Beispiel öffentlich-rechtliche Sender. Diese Adressen kann die alte Sonos ohne Bridge abspielen:

1. Auf der Website des Senders nach „Webradio“, „Stream-URL“ oder „Livestream-Adressen“ suchen. Oder auf https://www.radio-browser.info den Sender suchen und die Stream-URL ansehen.
2. Steht dort `https://…`, das `s` entfernen und testen, ob der Stream auch unter `http://…` erreichbar ist (zum Beispiel im Browser).
3. Die `http://`-Adresse wie oben beschrieben unter *TuneIn → Meine Radiosender* eintragen.

Das klappt nicht bei jedem Sender. Für die Lieblingssender lohnt sich der Versuch aber, bevor ihr ein Gerät einrichtet.

---

## Technik und Einstellungen

- `bridge.py`: Server (nur Python-Standardbibliothek plus `soco`)
- `static/index.html`: Web-Oberfläche
- `data/stations.json`: gespeicherte Sender

Umgebungsvariablen (für Termux in `config.env`):

| Variable | Bedeutung | Standard |
|---|---|---|
| `PORT` | Port der Bridge | `8080` |
| `SONOS_IPS` | feste Lautsprecher-IPs, kommagetrennt | leer (automatische Suche) |
| `PUBLIC_HOST` | IP, unter der die Sonos die Bridge erreicht | automatisch |
| `TRANSCODE` | `auto` / `always` / `never` | `auto` |
| `BITRATE` | MP3-Bitrate beim Umwandeln | `192k` |
| `WDR2_REGION` | Region für den vorbelegten WDR-2-Sender | `suedwestfalen` |

**So funktioniert es:**
- HTTPS-Streams werden unverändert durchgereicht. Das kostet kaum Rechenleistung, auch auf alten Handys.
- Playlists (`.pls`, `.m3u`) werden aufgelöst.
- HLS-Streams (`.m3u8`) werden mit ffmpeg in MP3 umgewandelt.
- Titel- und Interpreten-Infos (ICY-Metadaten) werden weitergereicht.
- Die Senderliste der Suche stammt aus dem freien Verzeichnis radio-browser.info.

**Auf einem normalen Rechner oder Raspberry Pi:**

```bash
pip install -r requirements.txt
```

```bash
python3 bridge.py
```
