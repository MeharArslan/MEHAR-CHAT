# Server address

Nothing here has been applied. DNS changes and deployment wait for the owner's approval.

## Chosen address
`meharchat.duckdns.org`, created by the owner on DuckDNS on 22 December 2026. It must point to the VPS: `187.127.145.48`. IPv6 stays empty.

The VPS also serves `meharbackup.duckdns.org` for the MEHAR FINANCE backup. That name and its settings are not touched.

DuckDNS is free but has had outages. A subdomain of an own domain would be steadier; moving later means a new APK for everyone.

## After approval
1. Check: `nslookup meharchat.duckdns.org` returns `187.127.145.48`.
2. On the VPS: a new nginx site for this name only, then a certificate for this name only. Existing sites are backed up first and not edited.
3. Put the address in `mehar.serverUrl` and build the APK. The address is inside the APK, so choose the lasting one before the first real release.
