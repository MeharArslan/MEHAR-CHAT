#!/usr/bin/env bash
# Runs the real deploy script on a throwaway Ubuntu 24.04 that imitates the VPS: other nginx sites, another database, apps on 3000 and 4100.
set -euxo pipefail
DEPLOY=$1; export MC_IP=127.0.0.1
echo '127.0.0.1 meharchat.duckdns.org meharbackup.duckdns.org' >> /etc/hosts
systemctl start postgresql; (cd / && runuser -u postgres -- createdb originconnect)
mkdir -p /srv/a && echo backup > /srv/a/index.html
for p in 3000 4100; do (cd /srv/a && nohup python3 -m http.server $p >/dev/null 2>&1 &); done
cert() { mkdir -p /etc/letsencrypt/live/$1; openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=$1" -addext "subjectAltName=DNS:$1" -keyout /etc/letsencrypt/live/$1/privkey.pem -out /etc/letsencrypt/live/$1/fullchain.pem 2>/dev/null; cp /etc/letsencrypt/live/$1/fullchain.pem /usr/local/share/ca-certificates/$1.crt; update-ca-certificates >/dev/null; }
declare -f cert > /srv/cert.sh; cert meharbackup.duckdns.org
rm -f /etc/nginx/sites-enabled/default
printf 'server { listen 80; server_name 127.0.0.1; root /srv/a; }\n' > /etc/nginx/sites-enabled/asai
printf 'server { listen 443 ssl; server_name meharbackup.duckdns.org; ssl_certificate /etc/letsencrypt/live/meharbackup.duckdns.org/fullchain.pem; ssl_certificate_key /etc/letsencrypt/live/meharbackup.duckdns.org/privkey.pem; location / { proxy_pass http://127.0.0.1:4100; } }\n' > /etc/nginx/sites-enabled/mfbackup
systemctl restart nginx; sum=$(cat /etc/nginx/sites-enabled/{asai,mfbackup} /etc/nginx/nginx.conf | sha256sum)
# Let's Encrypt cannot reach this machine: a stand-in proves the challenge folder is served, then makes a local certificate.
cat > /usr/local/bin/certbot <<'C'
#!/bin/bash
set -e; [ ! -e /srv/certbot-fails ] || { echo "certbot: simulated failure"; exit 1; }
mkdir -p /var/www/mehar-chat-acme/.well-known/acme-challenge; echo ok > /var/www/mehar-chat-acme/.well-known/acme-challenge/t
[ "$(curl -s http://meharchat.duckdns.org/.well-known/acme-challenge/t)" = ok ]; . /srv/cert.sh; cert meharchat.duckdns.org
C
chmod +x /usr/local/bin/certbot

echo "### wrong DNS changes nothing"
! MC_IP=9.9.9.9 bash -s < "$DEPLOY" || exit 1; [ ! -e /opt/mehar-chat ] && ! id mehar-chat
echo "### stops when npm fails, and a second try is allowed"
printf '#!/bin/sh\nexit 1\n' > /srv/npm; chmod +x /srv/npm; mkdir -p /srv/bad && mv /srv/npm /srv/bad/npm; ! PATH=/srv/bad:$PATH bash -s < "$DEPLOY" || exit 1; [ ! -f /etc/mehar-chat/env ]
echo "### a failure in the middle puts nginx back"
touch /srv/certbot-fails; ! bash -s < "$DEPLOY" || exit 1; [ ! -e /etc/nginx/sites-enabled/zz-mehar-chat ]; curl -sf https://meharbackup.duckdns.org/ | grep backup; rm /srv/certbot-fails
echo "### install (continues after the failed try)"
bash -s < "$DEPLOY" | tee /srv/out1; grep -q '^No change' /srv/out1; grep -q 'DONE' /srv/out1
[ "$sum" = "$(cat /etc/nginx/sites-enabled/{asai,mfbackup} /etc/nginx/nginx.conf | sha256sum)" ]
curl -sf https://meharbackup.duckdns.org/ | grep backup
echo "### only local ports, no password readable by others, service is confined"
ss -tlnH | grep -E ':(4200|4201) ' | grep -qv '127.0.0.1' && exit 1
[ "$(stat -c '%a %U %G' /etc/mehar-chat/env)" = '640 root mehar-chat' ]; ! runuser -u nobody -- cat /etc/mehar-chat/env
[ "$(ps -o user= -p "$(systemctl show -p MainPID --value mehar-chat)" | cut -c1-6)" = mehar- ]
echo "### admin, crash recovery, reboot settings"
mehar-chat create-user 03001234567 Ahmed Khan | grep "code:"; mehar-chat users | grep 'Ahmed Khan'; mehar-chat status
kill -9 "$(systemctl show -p MainPID --value mehar-chat)"; sleep 6; curl -sf https://meharchat.duckdns.org/health
systemctl is-enabled mehar-chat mehar-chat-backup.timer mehar-chat-health.timer; systemctl start mehar-chat-backup mehar-chat-health; ls /var/backups/mehar-chat
echo "### push key: a wrong file changes nothing; a right one is kept private and Google is asked"
env0=$(sha256sum /etc/mehar-chat/env); ! echo '{"type":"x"}' | mehar-chat set-push || exit 1; [ ! -e /etc/mehar-chat/fcm.json ] && [ "$env0" = "$(sha256sum /etc/mehar-chat/env)" ]
node -e 'const k=require("crypto").generateKeyPairSync("rsa",{modulusLength:2048}).privateKey.export({type:"pkcs8",format:"pem"});console.log(JSON.stringify({type:"service_account",project_id:"test",client_email:"x@y.z",private_key:k,token_uri:"https://oauth2.googleapis.com/token"}))' > /srv/k.json
mehar-chat set-push < /srv/k.json 2>&1 | tee /srv/push || true; grep -q 'refused the key' /srv/push
[ "$(stat -c '%a %U %G' /etc/mehar-chat/fcm.json)" = '640 root mehar-chat' ]; ! runuser -u nobody -- cat /etc/mehar-chat/fcm.json; curl -sf https://meharchat.duckdns.org/health
echo "### update keeps data"
env=$(sha256sum /etc/mehar-chat/env); bash -s < "$DEPLOY" | tee /srv/out2; grep -q DONE /srv/out2; [ "$env" = "$(sha256sum /etc/mehar-chat/env)" ]; mehar-chat users | grep 'Ahmed Khan'
[ -z "$(cd / && runuser -u postgres -- psql -XAtc "select 1 from pg_database where datname='mehar_chat_restore_test'")" ]
echo "### real client through nginx: activation and live socket"
cd "$(dirname "$0")/../backend" && NODE_EXTRA_CA_CERTS=/etc/letsencrypt/live/meharchat.duckdns.org/fullchain.pem node ../deploy/ci-client.mjs "$(mehar-chat create-user 03001234568 Sara | grep -oP "code: '\K[^']+")"
echo "ALL DEPLOY TESTS PASSED"
