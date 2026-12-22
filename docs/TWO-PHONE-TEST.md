# Acceptance test: two phones, two accounts

Release is blocked until every line passes on real phones. Phone A and phone B must be separate devices with separate accounts, one of them low-end. Record model, Android version, date and result.

**Messages**: 1. activate both with admin codes; 2. text both ways; 3. one tick, two ticks, blue ticks at the right moments; 4. typing, online, last seen; 5. edit, react, reply, copy; 6. delete for me / for everyone; 7. 50 fast messages stay in order.
**Bad network**: 8. A in aeroplane mode sends 10, then reconnects: all arrive once, in order; 9. kill A while sending: nothing lost or doubled; 10. switch Wi-Fi to mobile data; 11. restart the server during a chat.
**Push (real FCM)**: 12. B in background; 13. B swiped away; 14. B locked: text hidden; 15. B after reboot; 16. B after 8 hours idle; 17. tap opens the right chat; 18. no push after logout.
**Encryption**: 19. on Verify, each phone shows the other's key exactly, and the perf APK's encryption check passes on both; 20. server database dump holds no message text; 21. reinstall B: A is warned (and stops sending if B was verified), new messages open, old ones do not; 22. revoked phone cannot read or send; 23. file on the server is unreadable.
**Privacy**: 24. block and unblock; 25. read receipts off; 26. app lock and fingerprint; 27. last seen hidden.
**Performance** (perf APK, both phones): 28. paste the full report. Target: queries under 50 ms median, fewer than 5% of frames over 32 ms, memory under 250 MB after scrolling.
