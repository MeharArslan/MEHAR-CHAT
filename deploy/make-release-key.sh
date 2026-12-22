#!/data/data/com.termux/files/usr/bin/bash
# Run once in Termux on the owner's phone. Makes the key that proves an update of MEHAR CHAT is really from you,
# and stores it in the private repository's secrets. Nobody else sees it: not Claude, not the VPS.
set -euo pipefail
REPO=MeharArslan/MEHAR-CHAT; KEY=$HOME/mehar-chat-release.p12
pkg install -y openjdk-17 gh openssl-tool >/dev/null
gh auth status >/dev/null 2>&1 || gh auth login -h github.com -p https -w
if [ -f "$KEY" ]; then echo "A key exists already: $KEY. It must never be replaced, or phones refuse the update. Nothing was changed."; exit 1; fi
PASS=$(openssl rand -hex 24)
keytool -genkeypair -keystore "$KEY" -storetype PKCS12 -storepass "$PASS" -alias mehar -keyalg RSA -keysize 4096 -validity 12000 -dname "CN=MEHAR CHAT"
base64 -w0 "$KEY" | gh secret set KEYSTORE_B64 -R $REPO
printf %s "$PASS" | gh secret set KEYSTORE_PASSWORD -R $REPO
mkdir -p ~/storage/downloads 2>/dev/null || true
cp "$KEY" ~/storage/downloads/ && printf '%s\n' "$PASS" > ~/storage/downloads/mehar-chat-release-password.txt
echo; echo "DONE. Copy these two files from Downloads to a safe place (for example a USB stick), then delete them from Downloads:"
echo "  mehar-chat-release.p12"; echo "  mehar-chat-release-password.txt"
echo "If they are lost, no update can ever be installed over the app."
gh workflow run android.yml -R $REPO && echo "A signed build has been started."
