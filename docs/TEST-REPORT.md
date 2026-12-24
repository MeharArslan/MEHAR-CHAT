# Test report 0.4.1

Run [51176581434](https://github.com/MeharArslan/MEHAR-CHAT/actions/runs/51176581434): all jobs passed. **No physical phone has been tested yet.** Emulator tests touch the real screens of two separately installed copies against the real server: a debug build and the optimised build, which has the same code as the consumer APK plus the internal performance screen.

S = server tests (46). E = app engine with the real encryption library against the real server (50). U = emulator, touching the screen.

| Feature | Implemented | Tested | Test type | Remaining |
|---|---|---|---|---|
| Profile photo: choose, crop, upload, viewer | Yes | Yes | U Android 14, 16 | Physical phones |
| Photo upload crash | Fixed | Reproduced, then passes | U 10, 14, 16 | Second phone's own log was not available |
| One consumer app | Yes | Yes | CI checks the APK | Release key not made yet |
| Sign in with number and password | Yes | Yes | S, E, U | Accounts with an old PIN need one code first |
| New account: request, approval, code, password | Yes | Yes | S, U | No SMS |
| Forgotten password through a new link | Yes | Yes | S, U | The only inviter needs the server command for himself |
| Ticks and read receipts | Fixed | Yes | S, E, U | Physical phones |
| Photo in chat | Yes | Yes | E, U | Camera button not tested |
| Document | Yes | Yes | U | Opening in another app not tested |
| Video | Yes | **No** | | Sending and playing. Sent uncompressed, up to 100 MB |
| Audio file | Yes | **No** | | |
| Voice message, slide to cancel | Yes | Yes | U | Lock, listening before sending and speed not tested |
| Location from the map | Yes | Yes | U | "Current location" not tested |
| Swipe to reply, quoted message | Yes | Yes | U | |
| Forward, delete for everyone, delete chat | Yes | Yes | S, E, U | |
| Mark as unread | Yes | Yes | S, E, U | |
| Emoji keyboard, any reaction, removal | Yes | Yes | U | |
| "typing" / "recording audio" | Yes | Partly | S (typing) | The "recording" text not tested |
| Online and last seen | Yes | Partly | S, U | |
| App lock | Yes | **No** | | |
| Crash report question | Yes | Server side only | S | |
| Offline queue, restart, reconnect | Yes | Yes | E, U | |
| End-to-end encryption | Yes | Yes | 9 attack tests, E, U | Two physical phones; no outside audit |
| **Background push (FCM)** | Code ready | **No** | | Needs the Firebase project. Until then the phone checks about every 15 minutes, later if Android saves battery |
| Phone database upgrade from 0.4.0 | Written | **No** | | Not used now: the consumer app starts new |
| 200,000 messages | Yes | Queries and memory | U 14 | Smooth scrolling can only be judged on a phone; the emulator has no graphics chip |

# 0.4.2

Changed: the message being answered sits inside the text box; the highlight after "go to message" ends after about two seconds; photos open from the chat list and contacts; time inside the last line of a message; search inside a chat; message text size; camera button. The server did not change.

Now also tested on emulators, so the "No" and "not tested" entries above no longer hold for: camera photo, video sent, downloaded and played, voice lock and listening before sending, current location, app lock with the phone's PIN, crash report from the app to the server. "Recording audio" reaches the other person: server test.

Still open: physical phones, background push (needs the Firebase project), release key, outside audit.

# 0.5.0

Changed: selection bar with a reaction pill in place of the list of options; press and hold anywhere on a message; voice messages, photos and emoji panel redrawn; 6-digit codes; messages arrive while the app is closed, without Firebase and without being shown as online; special privacy for single accounts.

Server tests: special privacy refused to others, wrong tries end a code, a background connection receives and is not online. Emulator tests: selection on photo, caption, beside the bubble and on a voice message, a second message added by tap; two ticks and a notification with the app closed; special privacy switches in the app and in the database.

Not tested: how long phone makers (Vivo, Xiaomi, Oppo, Samsung) let the background connection live. Two physical phones. The real WhatsApp app opening with the code (the emulators have no WhatsApp).

# 0.5.2

Server tests 50/50, engine tests against the real server 52/52, install test on a clean server: passed. **Emulator tests written but not run**: GitHub's free minutes were used up. Not yet seen on any screen: notification photo, hidden text, gray and blue voice dot, blocked view, and the update of the phone's database from 0.5.1.

# 0.5.3

A reaction is the last line in the chat list until the next message. Engine tests 54/54.

# 0.5.3 (more)

Full-screen viewer for photos and videos (swipe, start by itself, buttons that go), search field and filter in the chat list, 30 minutes for deleting for everyone (no limit for the owner account).

Emulator tests of 0.5.3: Android 10 (chat), 16 (push, features) in several runs of the same day; the update of the database from 0.5.1 kept all messages.
