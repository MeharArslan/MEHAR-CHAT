# Security

## Encryption
Matrix Olm through vodozemac 0.12.0: authenticated one-to-one sessions. Not the Signal Protocol, and not post-quantum. Details and test results: `E2EE-LIBRARY.md`.

Each phone creates its own keys; the server receives public keys only. Text, edits, reactions, replies and file keys travel inside the encrypted envelope, which also names the chat, sender, recipient and message ID. Files follow Matrix's encrypted-attachment format: AES-256-CTR with a new key each, and a hash protected by the Olm message. **Not approved for production** until the two-phone test passes.

On the phone, private keys, sessions and login tokens are encrypted with a key held by the Android Keystore and excluded from backups. Message text is in the app's private database, protected by Android's own storage encryption but not by a second layer.

## What the server can still see
- Phone number, display name, about text, profile photo and privacy settings
- Who talks to whom, when, how often, and approximate message size
- Whether a message is a new message, edit, reaction or delete (not the emoji)
- Delivery and read times (read times only when both people allow receipts)
- Encrypted file size, IP address in the web server log, device name, last seen

## Known limitations
- **Trust in keys.** A dishonest server could hand out a false key. Users must compare keys on the Verify screen to rule that out. The app warns when a contact's key changes, and stops sending if that contact was verified.
- **New phone, no history.** Old messages cannot be decrypted on a new phone, by design.
- **Contact lookup** uses SHA-256 of the number. Phone numbers are guessable, so this hides them from casual view, not from the server operator. A daily limit slows bulk checking.
- **Phone ownership** is not proven by admin approval. `users.phone_verified_at` is reserved for a separate check.
- **Forwarded or saved content** cannot be recalled by "delete for everyone".
- **Rate-limit counters** are in memory and reset on restart. PIN lockouts are in the database and do not reset.
- **Push** depends on Google Play Services, internet and the phone's battery rules. Some brands stop background apps until battery optimisation is turned off.
- **No outside audit** of this application has been done.

## Invitations, contacts and app lock (0.4.0)

- An invitation link holds the one-time code. **Whoever opens it first gets the account**, so WhatsApp (or the app it is sent with) is trusted for that moment. It works once, for one number, for 24 hours, and a new code cancels the old one.
- Codes are **6 digits** since 0.5.0 because people expect that. A short code is only safe with a limit: five wrong tries end it, and the address limits still apply. The server keeps a slow hash, but a million possibilities can be tried against a stolen copy of the database while a code is open; that is why it lives one day at most.
- The app never sends anything through WhatsApp by itself. It opens WhatsApp with the text ready and the person presses send.
- **Background connection:** without Firebase the app keeps its own connection open when closed. The server then knows the phone is reachable, as every messenger's server does. Others see "delivered", never "online".
- **Special privacy** is set on the server for single accounts (`mehar-chat special <number> on`). The app shows the extra switches only to that account, and the server refuses them to all others. Hiding stays mutual: who hides last seen or online does not see it of others. It does not prove who owns the number.
- The number and code are after `#` in the link, so they are not in server or nginx logs. The page has no third-party content and may run only its own script.
- `meharchat://` is a custom address: another app on the same phone could register it too and catch the link. Install apps only from sources you trust.
- An inviter can sign a person's old phone out and hand the account to a new phone (recovery link). This needs the inviter's PIN and is written to `audit_logs`. It does not reveal old messages, and people who chat with that person see the changed-key warning.
- Contacts: only SHA-256 of each number is sent, and nothing is stored. Phone numbers are few enough that hashes can be guessed by whoever runs the server, so this is protection against storage, not against a dishonest server. Lookups are limited to 10,000 numbers per account per day.
- App lock uses the phone's own screen lock. It hides the app from someone holding the unlocked phone; it is not extra encryption.
- `android/app/test-signing.p12` signs **test** builds only. It is in the repository on purpose, like Android's debug key. The release needs its own private key.

## 0.4.1

- **Password on a new phone.** Number and password are enough, without a code. This is easier, and weaker than password plus code: someone who learns the password can sign in. It does not show them old messages, and people who chat with the account see the changed-key warning. Accounts that still have only a PIN keep needing a code.
- **No SMS.** Codes are made and checked by the server and handed over by an inviter. Nothing proves that a person owns a number except that the inviter knows them.
- **Files.** Photos, videos, sound and documents are encrypted on the phone (AES-256-CTR with SHA-256, Matrix attachment format). The key and small preview travel only inside the Olm message. On the phone they stay encrypted; opening a document in another app makes a readable copy that is erased at the next start.
- A sent photo is re-encoded, which removes its location data. **Videos, audio files and documents are sent as they are**, including any location or author data inside.
- **Map.** Choosing a place loads pictures from openstreetmap.org, which then sees the phone's address and the area looked at. The receiver loads nothing.
- **Notifications.** A push holds no sender and no text. The phone fetches and decrypts the message, then builds the notification itself, so previews do not weaken the encryption; they can be switched off.
- The message database on the phone is protected by Android's app isolation, not by an extra password.

- **Blocking (0.5.2).** The server accepts messages of a blocked person, shows one tick and drops the encrypted copy for the person who blocked. The blocked person is not told. Such messages are never delivered later.
- **Notifications (0.5.2).** With text switched off, only name and photo are given to Android. On a locked phone the text is hidden unless allowed. If Android has paused the app, a notification that already showed text may keep it when the phone is locked; the phone's own setting for sensitive notifications still applies.
