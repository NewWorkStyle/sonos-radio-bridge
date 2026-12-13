#!/data/data/com.termux/files/usr/bin/bash
# Ein-Befehl-Installer für die Sonos Radio Bridge auf einem Android-Handy (Termux).
#
# Aufruf in Termux:
#   curl -fsSL https://raw.githubusercontent.com/NewWorkStyle/sonos-radio-bridge/main/install.sh | bash
set -e

REPO="NewWorkStyle/sonos-radio-bridge"
BRANCH="main"
APP_DIR="$HOME/sonos-radio-bridge"

say() { printf '\n\033[1;33m==> %s\033[0m\n' "$*"; }

say "Bereite Termux vor …"
pkg upgrade -y -o Dpkg::Options::="--force-confnew" >/dev/null || pkg upgrade -y
pkg install -y curl tar >/dev/null

say "Lade die Sonos Radio Bridge herunter …"
TMP="$(mktemp -d)"
AUTH=()
[ -n "$GH_TOKEN" ] && AUTH=(-H "Authorization: Bearer $GH_TOKEN")
curl -fsSL "${AUTH[@]}" "https://api.github.com/repos/$REPO/tarball/$BRANCH" -o "$TMP/src.tgz"
tar xzf "$TMP/src.tgz" -C "$TMP"
SRC="$(find "$TMP" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
[ -n "$SRC" ] && [ -f "$SRC/bridge.py" ] || { echo "Download unvollständig – bitte erneut versuchen."; exit 1; }
mkdir -p "$APP_DIR"
cp -r "$SRC/." "$APP_DIR/"     # gespeicherte Sender und config.env bleiben erhalten
rm -rf "$TMP"

say "Installiere Python, ffmpeg und Zubehör (dauert einige Minuten) …"
bash "$APP_DIR/termux-setup.sh" >/dev/null

# Sonos-IP abfragen (bei einer Neuinstallation)
if ! grep -q '^SONOS_IPS=.\+' "$APP_DIR/config.env"; then
  echo
  echo "Die IP-Adresse der Sonos findest du in der Sonos-App unter"
  echo "  Einstellungen → System → Über mein Sonos-System  (Eintrag „IP-Adresse“, z. B. 192.168.178.50)"
  printf "IP-Adresse der Sonos eingeben (oder Enter für automatische Suche): "
  read -r SONOS_IP </dev/tty || SONOS_IP=""
  SONOS_IP="$(echo "$SONOS_IP" | tr -d ' ')"
  sed -i "s/^SONOS_IPS=.*/SONOS_IPS=$SONOS_IP/" "$APP_DIR/config.env"
fi

say "Starte die Bridge …"
pkill -f "sonos-radio-bridge/start.sh" 2>/dev/null || true
pkill -f "python bridge.py" 2>/dev/null || true
nohup "$APP_DIR/start.sh" >/dev/null 2>&1 &
sleep 6

IP=$(ip -4 addr show wlan0 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1)
say "Fertig! 🎉"
echo "Küchen-Ansicht:            http://localhost:8080/kueche"
echo "Von anderen Geräten:       http://${IP:-<IP-dieses-Handys>}:8080/kueche"
echo
echo "Wichtig für den Dauerbetrieb:"
echo "  • App „Termux:Boot“ einmal öffnen (Autostart nach Neustart)"
echo "  • Einstellungen → Akku → Hintergrundnutzungsbeschränkungen → „Nie in Standby versetzte Apps“ → Termux"
termux-open-url "http://localhost:8080/kueche" 2>/dev/null || true
