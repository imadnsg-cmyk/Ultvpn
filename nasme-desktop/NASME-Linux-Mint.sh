#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR="$APP_DIR/NASME.jar"

if ! command -v java >/dev/null 2>&1; then
  MSG="Java 17 or newer is required to run NASME.\n\nInstall it on Linux Mint with:\n  sudo apt update && sudo apt install -y default-jre"
  if command -v zenity >/dev/null 2>&1; then
    zenity --error --title="NASME — Java Required" --text="$MSG" || true
  else
    echo -e "$MSG"
  fi
  exit 1
fi

exec java -Dawt.useSystemAAFontSettings=on -Dswing.aatext=true -jar "$JAR" "$@"
