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
