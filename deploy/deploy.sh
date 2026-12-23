#!/usr/bin/env bash
# MEHAR CHAT server install / update. Run as root on the VPS. Safe to run again: it keeps the database, files and passwords.
# It adds its own user, folders, database, service and one nginx site. It edits nothing that belongs to another app,
# opens no port, and does not touch the firewall, PM2, or other databases and certificates.
set -Eeuo pipefail
DOMAIN=${MC_DOMAIN:-meharchat.duckdns.org}; IP=${MC_IP:-187.127.145.48}; VERSION=@VERSION@
PORT=4200; ADMIN_PORT=4201; U=mehar-chat; APP=/opt/mehar-chat; DATA=/var/lib/mehar-chat; CONF=/etc/mehar-chat; BK=/var/backups/mehar-chat
SITE=/etc/nginx/sites-available/zz-mehar-chat; LINK=/etc/nginx/sites-enabled/zz-mehar-chat; ACME=/var/www/mehar-chat-acme
say() { printf '\n>> %s\n' "$*"; }
die() { printf '\nSTOPPED: %s\n' "$*"; exit 1; }
pg() { (cd / && runuser -u postgres -- psql -XAtq -v ON_ERROR_STOP=1 "$@") </dev/null; }

# Other apps must answer the same before and after.
others() {
  for u in "https://meharbackup.duckdns.org/" "http://$IP/" "http://127.0.0.1:3000/" "http://127.0.0.1:4100/"; do
    echo "$u $(curl -s -o /dev/null -m 10 -w '%{http_code}' "$u" || true)"; done
  (cd / && runuser -u postgres -- psql -XAtq -c "select 'database '||datname from pg_database where datname not like 'mehar_chat%' order by 1") </dev/null
}

STAGE=check; NGINX_CHANGED=0; NEW_SITE=0; OLD_RELEASE=
undo() {
  trap - ERR; set +e
  printf '\nFAILED during: %s (line %s)\n' "$STAGE" "$1"
  if [ $NGINX_CHANGED = 1 ]; then
    if [ $NEW_SITE = 1 ]; then rm -f "$LINK"; else cp "$TMP/site.old" "$SITE"; fi
    nginx -t 2>/dev/null && systemctl reload nginx && echo "nginx is back as it was."
  fi
  if [ $STAGE != check ]; then
    if [ -n "$OLD_RELEASE" ]; then ln -sfn "$OLD_RELEASE" $APP/current; systemctl restart mehar-chat; echo "The previous version is running again."
    else systemctl disable --now mehar-chat 2>/dev/null; fi
    journalctl -u mehar-chat -n 15 --no-pager 2>/dev/null
  fi
  echo "Other apps were not changed. Send this output to Claude."; exit 1
}

main() {
  TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT; trap 'undo $LINENO' ERR
  say "Checking first (nothing is changed yet)"
  [ "$(id -u)" = 0 ] || die "run this as root"
  for c in node npm nginx certbot psql pg_dump curl openssl base64 tar; do command -v $c >/dev/null || die "$c is not installed"; done
  NODE=$(readlink -f "$(command -v node)"); NPM=$(command -v npm)
  [ "$(node -p 'process.versions.node.split(".")[0]')" -ge 20 ] || die "Node 20 or newer is needed"
  case $NODE in /root/*) die "Node is installed inside /root ($NODE); the service user cannot use it";; esac
  FIRST=1; [ -f $CONF/.ours ] && FIRST=0 # an earlier run of this script, finished or not
  if [ $FIRST = 1 ]; then
    for p in $PORT $ADMIN_PORT; do [ -z "$(ss -tlnH "sport = :$p")" ] || die "port $p is already used"; done
    [ -z "$(pg -c "select 1 from pg_database where datname='mehar_chat' union select 1 from pg_roles where rolname='mehar_chat'")" ] || die "a mehar_chat database or role already exists, and this script did not make it"
    for d in $APP $CONF $DATA; do [ ! -e $d ] || die "$d already exists"; done
  fi
  GOT=$(getent ahostsv4 "$DOMAIN" | awk 'NR==1{print $1}' || true)
  [ "$GOT" = "$IP" ] || die "$DOMAIN points to '${GOT:-nothing}', not to $IP. Fix it on duckdns.org first."
  nginx -t 2>"$TMP/n" || { cat "$TMP/n"; die "the existing nginx settings already have an error"; }
  [ "$(df -Pm / | awk 'NR==2{print $4}')" -gt 3000 ] || die "less than 3 GB of disk is free"
  others > "$TMP/before"; echo "Checks passed. Node $(node -v), address ok, ports ok."

  STAGE=files; say "User, folders and program files"
  id $U >/dev/null 2>&1 || useradd --system --home-dir $DATA --shell /usr/sbin/nologin $U
  install -d -m 755 $APP $APP/releases; install -d -m 750 -o root -g $U $CONF; install -d -m 700 -o $U -g $U $DATA $BK; touch $CONF/.ours
  [ -L $APP/current ] && OLD_RELEASE=$(readlink -f $APP/current)
  REL=$APP/releases/$VERSION-$(date -u +%Y%m%d%H%M%S); install -d -m 755 -o $U -g $U "$REL"
  payload | base64 -d | tar -xz --no-same-owner -C "$REL"; chown -R $U:$U "$REL"
  install -d -m 700 -o $U "$TMP/npm"; chmod 711 "$TMP"
  (cd "$REL" && runuser -u $U -- env HOME="$TMP/npm" PATH="$PATH" "$NPM" ci --omit=dev --no-audit --no-fund --loglevel=error) </dev/null
  chown -R root:root "$REL"

  STAGE=database; say "Database"
  if [ ! -f $CONF/env ]; then
    PW=$(openssl rand -hex 24)
    (umask 027; cat > $CONF/env.new <<EOF
DATABASE_URL=postgres://mehar_chat:$PW@127.0.0.1:5432/mehar_chat
DATA_DIR=$DATA
BACKUP_DIR=$BK
HOST=127.0.0.1
PORT=$PORT
ADMIN_PORT=$ADMIN_PORT
MAX_FILE_MB=100
MAX_STORAGE_GB=10
FILE_RETENTION_DAYS=30
NODE_ENV=production
EOF
    chgrp $U $CONF/env.new; mv $CONF/env.new $CONF/env); unset PW
  fi
  if [ -z "$(pg -c "select 1 from pg_roles where rolname='mehar_chat'")" ]; then
    PW=$(sed -n 's#^DATABASE_URL=postgres://mehar_chat:\([0-9a-f]*\)@.*#\1#p' $CONF/env)
    printf "create role mehar_chat login password '%s' connection limit 30;\n" "$PW" | (cd / && runuser -u postgres -- psql -XAtq -v ON_ERROR_STOP=1); unset PW
  fi
  if [ -z "$(pg -c "select 1 from pg_database where datname='mehar_chat'")" ]; then
    pg -c "create database mehar_chat owner mehar_chat"; pg -c "revoke all on database mehar_chat from public"
  fi
  if [ -n "$OLD_RELEASE" ]; then run_as "$OLD_RELEASE/deploy/backup.sh" > /dev/null; echo "Backup made before the update."; fi
  run_as "$NODE" "$REL/dist/cli.js" migrate
  ln -sfn "$REL" $APP/current

  STAGE=service; say "Service"
  cat > /etc/systemd/system/mehar-chat.service <<EOF
[Unit]
Description=MEHAR CHAT server
After=network-online.target postgresql.service
Wants=network-online.target
[Service]
User=$U
Group=$U
WorkingDirectory=$APP/current
EnvironmentFile=$CONF/env
ExecStart=$NODE --max-old-space-size=384 dist/main.js
Restart=always
RestartSec=3
MemoryMax=700M
LimitNOFILE=65536
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
CapabilityBoundingSet=
UMask=0077
ReadWritePaths=$DATA
[Install]
WantedBy=multi-user.target
EOF
  cat > /etc/systemd/system/mehar-chat-backup.service <<EOF
[Unit]
Description=MEHAR CHAT daily backup
[Service]
Type=oneshot
User=$U
EnvironmentFile=$CONF/env
ExecStart=$APP/current/deploy/backup.sh
Nice=10
EOF
  printf '[Unit]\nDescription=MEHAR CHAT daily backup\n[Timer]\nOnCalendar=*-*-* 21:30:00\nPersistent=true\n[Install]\nWantedBy=timers.target\n' > /etc/systemd/system/mehar-chat-backup.timer
  # Monitoring: if the server stops answering while the process still runs, restart it and leave a line in the log.
  cat > /etc/systemd/system/mehar-chat-health.service <<EOF
[Unit]
Description=MEHAR CHAT health check
[Service]
Type=oneshot
ExecStart=/bin/sh -c 'curl -sf -m 10 --retry 3 --retry-all-errors --retry-delay 5 http://127.0.0.1:$PORT/health >/dev/null || { echo "not answering, restarting"; systemctl try-restart mehar-chat; }'
EOF
  printf '[Unit]\nDescription=MEHAR CHAT health check\n[Timer]\nOnBootSec=3min\nOnUnitActiveSec=2min\n[Install]\nWantedBy=timers.target\n' > /etc/systemd/system/mehar-chat-health.timer
  cat > /usr/local/bin/mehar-chat <<EOF
#!/bin/sh
# MEHAR CHAT admin commands. Try: mehar-chat help
[ "\$(id -u)" = 0 ] || { echo "run as root"; exit 1; }
set -a; . $CONF/env; set +a; cd /
case "\$1" in
  status) systemctl --no-pager status mehar-chat | head -12; curl -s http://127.0.0.1:$PORT/health; echo; ls $BK | tail -3;;
  log) journalctl -u mehar-chat -n "\${2:-50}" --no-pager;;
  set-push) # the key stays in this folder, readable by the service only
    umask 077; N=$CONF/fcm.new; cat > \$N
    $NODE -e 'const k=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"));if(k.type!=="service_account"||!k.private_key||!k.project_id)process.exit(1);console.log("project: "+k.project_id)' \$N 2>/dev/null || { rm -f \$N; echo "this is not a Firebase service-account key; nothing changed"; exit 1; }
    chgrp $U \$N; chmod 640 \$N; mv \$N $CONF/fcm.json
    grep -q '^FCM_SERVICE_ACCOUNT=' $CONF/env || echo "FCM_SERVICE_ACCOUNT=$CONF/fcm.json" >> $CONF/env
    systemctl restart mehar-chat; sleep 3; curl -sf --retry 5 --retry-connrefused http://127.0.0.1:$PORT/health; echo; exec "\$0" check-push;;
  backup) exec runuser -u $U -- $APP/current/deploy/backup.sh;;
  *) exec runuser -u $U -- $NODE $APP/current/dist/cli.js "\$@";;
esac
EOF
  chmod 755 /usr/local/bin/mehar-chat
  systemctl daemon-reload; systemctl enable -q mehar-chat; systemctl restart mehar-chat
  for i in $(seq 30); do curl -sf -m 3 http://127.0.0.1:$PORT/health >/dev/null && break; [ "$i" -lt 30 ] || false; sleep 1; done
  echo "Server answers on 127.0.0.1:$PORT (not reachable from outside)."

  STAGE=https; say "Address and HTTPS"
  tar -czf "$BK/nginx-before-$(date -u +%Y%m%d%H%M%S).tar.gz" -C /etc nginx
  if [ -e $LINK ]; then cp $SITE "$TMP/site.old"; else NEW_SITE=1; fi
  install -d -m 755 $ACME
  if [ ! -f /etc/letsencrypt/live/$DOMAIN/fullchain.pem ]; then
    printf 'server {\n    listen 80;\n    server_name %s;\n    location /.well-known/acme-challenge/ { root %s; }\n    location / { return 404; }\n}\n' "$DOMAIN" "$ACME" > $SITE
    NGINX_CHANGED=1; ln -sfn $SITE $LINK; nginx -t 2>"$TMP/n" || { cat "$TMP/n"; false; }; systemctl reload nginx; sleep 1
    certbot certonly --webroot -w $ACME -d "$DOMAIN" --cert-name "$DOMAIN" --non-interactive --keep-until-expiring --deploy-hook "systemctl reload nginx" </dev/null
  fi
  NGINX_CHANGED=1
  # No http2 or ssl_protocols here: nginx would apply them to the other sites on port 443 as well.
  cat > $SITE <<EOF
# MEHAR CHAT. Named zz- so that it never becomes the default site.
map \$http_upgrade \$mehar_chat_connection { default upgrade; '' ''; }
server {
    listen 80;
    server_name $DOMAIN;
    location /.well-known/acme-challenge/ { root $ACME; }
    location / { return 301 https://\$host\$request_uri; }
}
server {
    listen 443 ssl;
    server_name $DOMAIN;
    ssl_certificate /etc/letsencrypt/live/$DOMAIN/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/$DOMAIN/privkey.pem;
    add_header Strict-Transport-Security "max-age=31536000" always;
    access_log off;
    client_max_body_size 105m;
    client_body_timeout 120s;
    location / {
        proxy_pass http://127.0.0.1:$PORT;
        proxy_http_version 1.1;
        proxy_set_header Host \$host;
        proxy_set_header X-Real-IP \$remote_addr;
        proxy_set_header X-Forwarded-For \$remote_addr;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header Upgrade \$http_upgrade;
        proxy_set_header Connection \$mehar_chat_connection;
        proxy_request_buffering off;
        proxy_buffering off;
        proxy_read_timeout 120s;
        proxy_send_timeout 120s;
    }
}
EOF
  ln -sfn $SITE $LINK; nginx -t 2>"$TMP/n" || { cat "$TMP/n"; false; }; systemctl reload nginx; sleep 1
  curl -sf -m 15 --retry 3 "https://$DOMAIN/health"; echo " <- https://$DOMAIN/health"
  [ "$(curl -s -o /dev/null -m 15 -w '%{http_code}' "https://$DOMAIN/v1/me")" = 401 ]
  [ "$(curl -s -o /dev/null -m 15 -w '%{http_code}' "https://$DOMAIN/admin/users")" = 404 ] # admin is not on the public address
  [ "$(curl -s -m 15 "https://$DOMAIN/socket.io/?EIO=4&transport=polling" | cut -c1-6)" = '0{"sid' ]
  # Everything works from here on, so a problem below must not take the server down.
  STAGE=check; NGINX_CHANGED=0

  say "Backup and restore test"
  systemctl enable -q --now mehar-chat-backup.timer mehar-chat-health.timer
  B=$(run_as $APP/current/deploy/backup.sh | tail -1)
  [ -z "$(pg -c "select 1 from pg_database where datname='mehar_chat_restore_test'")" ]
  pg -c "create database mehar_chat_restore_test owner mehar_chat"
  RT=0; (set -a; . $CONF/env; cd /; runuser -u $U -- $APP/current/deploy/restore-test.sh "$B" "${DATABASE_URL%/*}/mehar_chat_restore_test") </dev/null || RT=1
  pg -c "drop database mehar_chat_restore_test"; [ $RT = 0 ]
  # Keep the three newest program versions.
  ls -1d $APP/releases/* | sort -t- -k3 | head -n -3 | while read -r r; do [ "$r" = "$(readlink -f $APP/current)" ] || rm -rf -- "$r"; done

  say "Other apps, before and after"
  others > "$TMP/after"
  if diff "$TMP/before" "$TMP/after"; then cat "$TMP/after"; echo "No change."; else echo "WARNING: something answers differently (see above)."; fi
  say "DONE. MEHAR CHAT $VERSION is live at https://$DOMAIN"
  echo "Next: mehar-chat create-user <mobile number> <name>"
}
run_as() { (set -a; . $CONF/env; set +a; cd /; exec runuser -u $U -- "$@") </dev/null; }
payload() { cat <<'PAYLOAD'
@PAYLOAD@
PAYLOAD
}
main "$@"
