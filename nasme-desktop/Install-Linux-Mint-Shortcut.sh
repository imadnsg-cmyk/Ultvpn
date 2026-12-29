#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST_DIR="$HOME/.local/share/applications"
ICON_DIR="$HOME/.local/share/icons"

mkdir -p "$DEST_DIR" "$ICON_DIR"
cp "$APP_DIR/nasme-icon.png" "$ICON_DIR/nasme.png"
chmod +x "$APP_DIR/NASME-Linux-Mint.sh"

cat > "$DEST_DIR/nasme.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=NASME
GenericName=VPN Client
Comment=Fast one-tap VPN powered by Imadlibrary
Exec="$APP_DIR/NASME-Linux-Mint.sh"
Icon=$ICON_DIR/nasme.png
Terminal=false
Categories=Network;Security;
StartupWMClass=com.nasme.desktop.NasmeMain
EOF

chmod +x "$DEST_DIR/nasme.desktop"
update-desktop-database "$DEST_DIR" >/dev/null 2>&1 || true

MSG="NASME shortcut installed! Open your Linux Mint Menu → Internet → NASME."
if command -v zenity >/dev/null 2>&1; then
  zenity --info --title="NASME Installed" --text="$MSG" || true
fi
echo "$MSG"
