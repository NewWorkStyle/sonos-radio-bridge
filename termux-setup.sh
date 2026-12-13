#!/data/data/com.termux/files/usr/bin/bash
# Einrichtung der Sonos Radio Bridge auf einem alten Android-Handy (Termux).
# Aufruf in Termux:  bash termux-setup.sh
set -e

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
echo "==> Installiere Pakete (dauert ein paar Minuten) …"
pkg upgrade -y -o Dpkg::Options::="--force-confnew" || pkg upgrade -y
pkg install -y python python-lxml ffmpeg termux-api
pip install --upgrade soco certifi

# Konfigurationsdatei anlegen, falls noch nicht vorhanden
if [ ! -f "$APP_DIR/config.env" ]; then
  cat > "$APP_DIR/config.env" <<'EOF'
# IP-Adresse(n) der Sonos-Lautsprecher, kommagetrennt.
# Am besten im Router eine feste IP für die Sonos vergeben und hier eintragen.
# (Android filtert oft die automatische Suche – damit klappt es trotzdem.)
SONOS_IPS=
# Port der Bridge
PORT=8080
# auto = nur bei Bedarf umwandeln, always = immer nach MP3 umwandeln
TRANSCODE=auto
# WDR-2-Region: rheinland, ruhrgebiet, muensterland, ostwestfalen,
# suedwestfalen, bergischesland, aachenundregion
WDR2_REGION=suedwestfalen
EOF
fi

# Startskript
cat > "$APP_DIR/start.sh" <<EOF
#!/data/data/com.termux/files/usr/bin/bash
termux-wake-lock
cd "$APP_DIR"
set -a; . ./config.env; set +a
while true; do
  python bridge.py >> "$APP_DIR/bridge.log" 2>&1
  echo "Bridge beendet – Neustart in 5 s" >> "$APP_DIR/bridge.log"
  sleep 5
done
EOF
chmod +x "$APP_DIR/start.sh"

# Autostart nach dem Einschalten (benötigt die App „Termux:Boot“):
# Bridge starten und danach die Küchen-Ansicht im Browser öffnen
mkdir -p ~/.termux/boot
cat > ~/.termux/boot/sonos-radio-bridge <<EOF
#!/data/data/com.termux/files/usr/bin/bash
"$APP_DIR/start.sh" &
sleep 20
termux-open-url http://localhost:8080/kueche
EOF
chmod +x ~/.termux/boot/sonos-radio-bridge

IP=$(ip -4 addr show wlan0 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1)
echo
echo "==> Fertig!"
echo "1. Trage die Sonos-IP in $APP_DIR/config.env ein:  nano $APP_DIR/config.env"
echo "2. Starte die Bridge:                              $APP_DIR/start.sh"
echo "3. Küchen-Ansicht auf diesem Handy:                 http://localhost:8080/kueche"
echo "   Von anderen Geräten im WLAN:                     http://${IP:-<IP-dieses-Handys>}:8080"
