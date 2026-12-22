# Install, upgrade, back up

**Phones.** Open `https://meharchat.duckdns.org/app` (or an invitation link) and install. There is one app, `com.mehar.chat`. Remove the older test apps ("MEHAR CHAT" from `app-perf.apk` or `app-debug.apk`); they are separate apps and cannot be upgraded. Later versions install over this one as long as they are signed with the same key.

**Release key.** Until `deploy/make-release-key.sh` has been run once in Termux, the app is signed with the test key in this repository. Changing the key later means one more reinstall on every phone, and messages on the phone are lost with it. Do it before inviting people.

**Server.** Run the newest `deploy-mehar-chat.sh` as root. It keeps the database and files, makes a backup first, and goes back by itself if something fails. Then `mehar-chat publish-app < MEHAR-CHAT.apk`.

**Server backup.** Daily at 02:30 Pakistan time, 7 kept, in `/var/backups/mehar-chat`; `mehar-chat backup` makes one now. Test one with `deploy/restore-test.sh`. These copies are on the same VPS, so copy them somewhere else from time to time.

**Messages** exist only on phones. There is no message backup: a lost phone means lost messages. A server backup cannot bring them back, because the server never had them in readable form.

