# API

JSON over HTTPS. Send `Authorization: Bearer <accessToken>` everywhere except the three calls marked open. Errors: `{"error":"code", ...}`. Binary values are base64. IDs are UUIDs. `429` includes `retryAfterMs` when known.

## Account
| Call | Body / result |
|---|---|
| `POST /v1/auth/activate` (open) | `phone, code, pin, device{name, suite, identity, keys{reusable[], oneTime[]}}` → `userId, deviceId, deviceNumber, deviceSecret, accessToken, refreshToken, accessExpiresAt` |
| `POST /v1/auth/login` (open) | `phone, pin, deviceId, deviceSecret` → tokens. Five wrong PINs lock for 15 minutes, then longer |
| `POST /v1/auth/refresh` (open) | `refreshToken` → new pair. The old one works 60 more seconds, for a lost reply; later reuse closes the session |
| `POST /v1/auth/logout` | |
| `POST /v1/auth/pin` | `currentPin, newPin`; other devices are logged out |
| `GET / PATCH /v1/me` | `displayName, about, lastSeenVisible, profileVisible (everyone, chats, nobody), readReceipts`. `onlineVisible` and `typingVisible` only for accounts with special privacy (`special: true`), otherwise 403 `not_available`; for everybody else online follows last seen |
| `PUT / DELETE /v1/me/avatar` | JPEG, PNG or WebP, up to 1 MB |
| `DELETE /v1/me` | `pin`; permanent |
| `GET /v1/devices`, `DELETE /v1/devices/:id` | |
| `PUT / DELETE /v1/push-token` | `token` |

The socket handshake takes `auth.front` (false = connected in the background) and the event `front {on}` changes it. Only connections in front count as online; every connection receives messages and delivery receipts.

For last seen and online, `everyone` and `chats` currently behave the same: only people who share a chat can see them.

## People and keys
| Call | Notes |
|---|---|
| `POST /v1/contacts/lookup` | `hashes[]` = SHA-256 of E.164 numbers, max 500 → registered users |
| `GET /v1/users/:id`, `GET /v1/users/:id/avatar` | Follows privacy settings |
| `GET /v1/users/:id/devices` | Active devices with `suite` and `identity`; requires a shared chat |
| `GET /v1/users/:id/keys?deviceId=` | The same plus `reusable[]` and at most one key per slot in `oneTime[]`. Uses up one-time keys |
| `GET / PUT /v1/keys` | Remaining count / upload `reusable[], oneTime[]` |

A key is `{slot, keyId, data}`. `suite`, `identity`, `data` and the envelope `type` belong to the encryption library; the server does not interpret them.
| `GET /v1/blocks`, `PUT / DELETE /v1/blocks/:userId` | |

## Conversations and messages
| Call | Notes |
|---|---|
| `POST /v1/conversations` | `userId` → `id, created` |
| `GET /v1/conversations` | Includes unread count, pin, mute, archive |
| `PATCH /v1/conversations/:id` | `pinned, archived, mutedUntil, clear` |
| `GET /v1/conversations/:id/messages?before=&limit=` | Metadata only |
| `POST /v1/messages` | Same body as `send_message` |
| `DELETE /v1/messages/:id` | Delete for everyone |
| `POST /v1/receipts/delivered` / `read` | `messageIds[]` / `conversationId, upToSeq` |
| `GET /v1/sync?since=<cursor>` | `reset, cursor, more, events[], messages[]`. Repeat while `more`. On `reset`, reload the lists |

**Message body:** `id` (created on the phone), `conversationId`, `kind` (`message`, `edit`, `reaction`), `targetId`, `attachmentIds[]`, `envelopes[{deviceId, type, ciphertext}]`. There must be one envelope for every active device of the other person and every other device of your own. If not, the reply is `409 device_mismatch` with `missing` and `extra`: fetch keys, encrypt again and resend with the same `id`.

## Files
1. `POST /v1/attachments` `{size, sha256}` of the encrypted file → `id`
2. `PATCH /v1/attachments/:id` with header `Upload-Offset` and raw bytes. After a dropped connection, read `GET /v1/attachments/:id/status` and continue
3. Send a message with the ID in `attachmentIds`; put the key, name and type inside the encrypted text
4. `GET /v1/attachments/:id` (supports `Range`)

## Socket.IO
Connect to `/socket.io` with `auth: { token }`. `ready` arrives after the token is accepted.

| Phone sends (each is acknowledged with `{ok}`) | Phone receives |
|---|---|
| `authenticate {token}` after a refresh | `token_expired` |
| `send_message` | `message_ack`, `receive_message` |
| `message_delivered {messageIds}` | `message_delivered` |
| `message_read {conversationId, upToSeq}` | `message_read` |
| `typing_start`, `typing_stop {conversationId}` | same names, with `userId` |
| `presence {userId}` | `user_online`, `user_offline` |
| | `message_deleted`, `conversation_update`, `devices_changed` |

Events carrying `seq` are also in `/v1/sync`. If a `seq` is skipped, call sync.

## Admin (127.0.0.1 only)
`POST /admin/login`, then: `GET /admin/users`, `GET /admin/users/:id/devices`, `GET /admin/logs` (viewer); `POST /admin/users`, `POST /admin/users/:id/code`, `.../disable`, `.../enable`, `DELETE /admin/users/:id/devices/:device` (operator); `DELETE /admin/users/:id`, `POST /admin/admins` (owner).

## Invitations and privacy (0.4.0)

| Call | Who | What |
|---|---|---|
| `GET /v1/me` | everyone | now also `avatar` (ID that changes with the photo), `canInvite`, `aboutVisible` |
| `PATCH /v1/me` | everyone | also `aboutVisible`: `everyone`, `chats`, `nobody` |
| `GET /v1/users/:id`, `GET /v1/conversations`, `POST /v1/contacts/lookup` | everyone | `avatar` is null when the photo is hidden from the caller; conversations also have `blocked` |
| `GET /v1/invites` | inviters | everyone with an account or an open invitation |
| `POST /v1/invites` `{phone,name}` | inviters | makes the account if needed and returns a one-time code; 409 `already_joined` for active accounts |
| `POST /v1/invites/recovery` `{phone,pin}` | inviters | one-time code for a lost phone or PIN; needs the inviter's own PIN |
| `GET /i` | public | invitation page; number and code are after `#`, so the server never sees them |
| `GET /app` | public | the APK put there with `mehar-chat publish-app < app.apk` |

An inviter is chosen on the server: `mehar-chat inviter <phone> on|off`.

## 0.4.1

| Call | What |
|---|---|
| `POST /v1/auth/login/new-phone` `{phone,password,device}` | Existing account on a new phone. Needs a password (8+ characters, letters and more); a PIN gives 403 `code_needed`. 5 tries per number in 15 minutes and 20 a day, the same for numbers without an account |
| `POST /v1/auth/code/request` `{phone,name}` | Always 202. Inviters see it and decide. No SMS is sent |
| `POST /v1/auth/code/check` `{phone,code}` | `valid`, `expired` or `invalid` |
| `POST /v1/crash` | Crash report, only after the person agreed |
| `GET /v1/invites` | also `requests`; `DELETE /v1/invites/requests/:phone` ignores one |
| `PATCH /v1/conversations/:id` | also `unread`, and `remove` (delete chat, only for the caller) |
| `GET /v1/messages/:id/info` | sent, delivered and read times of my own message |
| `typing_start` | also `what`: `text` or `audio`; only reaches people who may see "online" |

| `POST /v1/receipts/played` | `messageIds[]`: voice messages listened to. The sender gets `message_played`; nothing happens while either side has read receipts off |
**Deleting.** "For everyone" works for 30 minutes after sending (`DELETE_WINDOW_MINUTES`), only for one's own messages. Accounts with `special` have no limit. "Delete chat" clears only the caller's side.
