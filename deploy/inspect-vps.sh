#!/usr/bin/env bash
# MEHAR CHAT - Phase 1 VPS inspection. READ-ONLY: installs nothing, changes nothing, restarts nothing.
# Prints no passwords, keys, .env values or environment variables.
export LC_ALL=C
h() { printf '\n===== %s =====\n' "$1"; }
have() { command -v "$1" >/dev/null 2>&1; }

h SYSTEM
grep PRETTY_NAME /etc/os-release; uname -rm; uptime; nproc; timedatectl 2>/dev/null | grep -E 'Time zone|synchronized'
h MEMORY; free -m; swapon --show
h DISK; df -hT -x tmpfs -x devtmpfs -x overlay
h "TOP MEMORY PROCESSES"; ps -eo pid,user,rss,comm --sort=-rss | head -16
h "LISTENING PORTS"; ss -tulnpH 2>/dev/null | awk '{print $1,$5,$7}' | sort -u
h VERSIONS
have node && node -v; have npm && echo "npm $(npm -v)"; have psql && psql --version
have redis-server && redis-server --version; have docker && docker --version
have nginx && nginx -v 2>&1; have certbot && certbot --version 2>&1; have caddy && caddy version; have apache2 && apache2 -v | head -1
h "RUNNING SERVICES"; systemctl list-units --type=service --state=running --no-legend --no-pager | awk '{print $1}'
h "FAILED SERVICES"; systemctl --failed --no-legend --no-pager
h PM2
have pm2 && pm2 jlist 2>/dev/null | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{try{for(const p of JSON.parse(s.slice(s.indexOf("["))))console.log(p.name,p.pm2_env.status,"restarts="+p.pm2_env.restart_time,Math.round(p.monit.memory/1048576)+"MB",p.pm2_env.pm_cwd)}catch(e){console.log("pm2 list unreadable")}})'
h DOCKER; have docker && docker ps --format '{{.Names}} | {{.Image}} | {{.Status}} | {{.Ports}}'
h "POSTGRES (names and sizes only)"
if have psql && id postgres >/dev/null 2>&1; then
  (cd / && runuser -u postgres -- psql -XAtc "select datname||' | '||pg_size_pretty(pg_database_size(datname)) from pg_database where not datistemplate" \
    -c "select 'role: '||rolname from pg_roles where rolname !~ '^pg_'" \
    -c "select name||' = '||setting from pg_settings where name in ('port','listen_addresses','max_connections','shared_buffers')") 2>&1
fi
h NGINX
ls -l /etc/nginx/sites-enabled /etc/nginx/conf.d 2>/dev/null
have nginx && nginx -T 2>/dev/null | grep -E '^# configuration file|^\s*(listen|server_name|proxy_pass|client_max_body_size|root)\s' 
h "CERTIFICATES"; have certbot && certbot certificates 2>/dev/null | grep -E 'Certificate Name|Domains|Expiry'
h FIREWALL
have ufw && ufw status verbose; have nft && nft list tables 2>/dev/null
h "SSH POLICY"; sshd -T 2>/dev/null | grep -E '^(port|permitrootlogin|passwordauthentication|pubkeyauthentication) '
h "APP FOLDERS (sizes only)"; du -xsh /opt/* /var/www/* /srv/* /home/* 2>/dev/null
h "CRON FILE NAMES"; ls /etc/cron.d /var/spool/cron/crontabs 2>/dev/null
h "OUTBOUND CHECK"
for u in https://fcm.googleapis.com https://oauth2.googleapis.com https://registry.npmjs.org; do
  echo "$u -> $(curl -s -m 10 -o /dev/null -w '%{http_code}' "$u")"; done
echo; echo "===== DONE (nothing was changed) ====="
