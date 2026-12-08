#!/usr/bin/env bash
# Generates a release keystore for App Drawer and prints the values for the GitHub secrets.
# Keep the .jks file safe (password manager / backup): losing it means you can't update the app in place.
set -euo pipefail
OUT="${1:-app-drawer-release.jks}"
ALIAS="${KEY_ALIAS:-appdrawer}"
PASS="${KEYSTORE_PASSWORD:-$(openssl rand -base64 18 | tr -d '/+=')}"
keytool -genkeypair -v -keystore "$OUT" -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 36500 \
  -storepass "$PASS" -keypass "$PASS" -dname "CN=App Drawer, O=Personal"
echo
echo "Add these repository secrets (Settings > Secrets and variables > Actions):"
echo "  KEYSTORE_BASE64   = $(base64 -w0 "$OUT")"
echo "  KEYSTORE_PASSWORD = $PASS"
echo "  KEY_ALIAS         = $ALIAS"
echo "  KEY_PASSWORD      = $PASS"
