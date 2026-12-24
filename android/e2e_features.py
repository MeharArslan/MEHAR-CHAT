# Part of e2e.py: media, voice, emoji, replies, photos and sign-in. A = debug build, B = the optimised build people get.
sh('convert', '-size', '1200x900', 'plasma:tomato-steelblue', 'p1.jpg'); sh('adb', 'push', 'p1.jpg', '/sdcard/Pictures/p1.jpg'); open('test.pdf', 'wb').write(b'%PDF-1.4\n%%EOF\n' + os.urandom(300_000)); sh('adb', 'push', 'test.pdf', '/sdcard/Download/test.pdf')
adb('content', 'call', '--uri', 'content://media', '--method', 'scan_volume', '--arg', 'external_primary', check=False)
for p in (A, B):
    for x in ('READ_CONTACTS', 'RECORD_AUDIO', 'ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION'): adb('pm', 'grant', p, 'android.permission.' + x)
def pick_photo():
    b = wait('Photo taken on', 30); tap(still(lambda: b)); time.sleep(1)
    for x in ('Add (1)', 'Add', 'Done'):
        if find(x): tap(find(x)); break
start(A); tap(wait('New chat')); tap(still(lambda: wait('Bilal_Lahore', 40))); wait('Say salam'); send('Salam pehla')
start(B); tap(wait('Ali')); wait('Salam pehla'); time.sleep(1)

# --- profile photo: choose, crop, save, and the app is still where it was
home(B); tap(wait('Settings', exact=True)); tap(still(lambda: wait('+923001110002'))); tap(still(lambda: wait('Add photo'))); pick_photo(); wait('Move and zoom', 30); time.sleep(2); shot('crop'); adb('input', 'swipe', str(w // 2), str(h // 2), str(w // 2 + 150), str(h // 2), '300'); tap(still(lambda: wait('Save', exact=True))); wait('Change photo', 40); no_crash('photo upload'); shot('profile')
assert sql("SELECT avatar_file IS NOT NULL FROM users WHERE phone = '+923001110002'") == 't'; tap(wait('Show photo', 5) if find('Show photo') else [w // 2 - 20, 420, w // 2 + 20, 460]); time.sleep(2); shot('dpview'); back()
adb('am', 'force-stop', B); start(B); wait('Ali'); time.sleep(3); no_crash('restart after photo upload'); ok('profile photo: crop, upload, restart, on the optimised build')
start(A); time.sleep(4); no_crash('other person sees the photo'); ok('the other person sees the photo and nothing stops')

# --- a photo in the chat
if not find('Attach'): tap(wait('Bilal'))
tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Gallery'))); pick_photo(); wait('Send to Bilal', 30); shot('preview'); write('Add a caption', 'dekho PIC1'); tap(still(lambda: wait('Send', exact=True))); wait('PIC1', 30); ticked(); ok('photo encrypted, uploaded and sent')
start(B); tap(wait('Ali')); wait('PIC1'); time.sleep(4); shot('photochat'); b = find('Photo', True) or find('Photo'); tap(b); time.sleep(1); wait('Photo', 20); shot('viewer'); time.sleep(6); assert not find('Reply', True), 'buttons did not go: ' + str(words()); assert not find('cannot be opened'); shot('viewerbare')
def bars(label):
    # The buttons go by themselves; a slow emulator may need more than one tap to catch them.
    for _ in range(8):
        b = find(label, True)
        if b: return b
        tap([w // 2 - 5, h // 3, w // 2 + 5, h // 3 + 10])
    shot('missing'); raise SystemExit(f'no {label}: ' + str(words()))
tap(bars('Reply')); adb('input', 'text', 'VIEWREPLY'); tap(still(lambda: wait('Send', exact=True))); time.sleep(2); hide(); back() if not find('More options') else None; wait('VIEWREPLY', 20); ok('photo opened full screen, buttons go and come, answered from there')
for f in os.listdir(os.environ['DATA_DIR'] + '/files'):
    x = open(os.environ['DATA_DIR'] + '/files/' + f, 'rb').read(4); assert x[:2] != b'\xff\xd8' and x[:4] != b'%PDF', 'readable file on the server'
ok('the server holds only encrypted files')

# --- document
start(A); tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Document'))); tap(still(lambda: wait('test.pdf', 30))); time.sleep(1)
if find('SELECT') or find('Select', True): tap(find('SELECT') or find('Select', True))
wait('Send to Bilal', 30); tap(still(lambda: wait('Send', exact=True))); wait('test.pdf', 30); start(B); wait('test.pdf', 60); tap(still(lambda: wait('Download', exact=True))); time.sleep(4); assert not find('Try again') and not find('Download', True); ok('document sent and downloaded')

# --- voice
start(A); b = still(lambda: wait('Hold to record')); long(b, 2500); time.sleep(2); shot('voice')
if find('microphone is being used'): print('SKIP voice: this emulator has no microphone')
else:
    wait('Play', 20, True); wait('Not played yet', 20); start(B); wait('Play', 60, True); wait('Not played yet'); shot('unheard'); time.sleep(3); start(A); wait('Not played yet'); wait('Read', 20, True); shot('seen'); ok('voice message seen but not heard: blue ticks, gray microphone and dot')
    start(B); tap(wait('Play', exact=True)); time.sleep(1); shot('playing'); time.sleep(4); wait('Played', 20, True); start(A); wait('Played', 30, True); shot('heard'); no_crash('voice'); ok('voice message played: blue on both phones')
    start(A); b = still(lambda: wait('Hold to record')); x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2; n = sql('SELECT count(*) FROM messages'); adb('input', 'swipe', str(x), str(y), str(x - 500), str(y), '1500'); time.sleep(2); assert sql('SELECT count(*) FROM messages') == n; ok('sliding away cancels a recording')

# --- emoji, reaction from the full list, removing it
start(A); tap(still(lambda: wait('Emoji', exact=True))); wait('Search emoji'); time.sleep(2); tap(still(lambda: wait('Smileys'))); time.sleep(1); shot('emoji'); tap(still(lambda: wait('grinning face'))); time.sleep(.5); tap(still(lambda: wait('Send', exact=True))); start(B); wait('\U0001F600', 30); ok('emoji keyboard')
start(A); b = still(lambda: wait('\U0001F600')); long(b); wait('Cancel selection'); shot('menu'); tap(wait('More emoji')); tap(still(lambda: wait('Search emoji'))); write('Type to search', 'rocket'); tap(still(lambda: wait('rocket', exact=False) if not find('\U0001F680') else find('\U0001F680'))); time.sleep(2); start(B); wait('\U0001F680', 30); shot('reaction'); ok('any emoji as reaction, seen by the other person')
home(A); wait('You reacted \U0001F680 to'); shot('reactionlist'); home(B); wait('Reacted \U0001F680 to', 20); chat(B, 'Ali'); chat(A, 'Bilal'); ok('reaction is the last line in the chat list of both')
start(A); tap(still(lambda: wait('\U0001F680'))); tap(still(lambda: wait('Tap to remove'))); time.sleep(2); start(B); time.sleep(2); assert not find('\U0001F680'); ok('own reaction removed on both sides')

# --- press and hold anywhere on a message selects it
chat(A, 'Bilal'); b = wait('PIC1'); long(b); wait('Cancel selection'); assert find('1', True); shot('select'); tap(wait('Cancel selection'))
b = still(lambda: find('Photo', True) or wait('Photo')); long(b); wait('Cancel selection'); assert not find('Save', True), 'the photo opened instead'; tap(wait('Cancel selection')); time.sleep(.5)
b = still(lambda: wait('\U0001F600')); long([20, b[1], 60, b[3]]); wait('Cancel selection'); b2 = wait('PIC1'); tap(b2); time.sleep(.6); assert find('2', True), 'second one not added: ' + str(words()); shot('select2'); tap(wait('Cancel selection'))
if find('Play', True): b = find('Play', True); long([b[2] + 60, b[1], b[2] + 160, b[3]]); wait('Cancel selection'); tap(wait('Cancel selection'))
ok('press and hold selects: on the picture, the caption, beside the bubble and on a voice message; a tap adds another')

# --- messages arrive while the app is closed, without being online
home(B); adb('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(2); chat(A, 'Bilal'); time.sleep(2); assert not find('online', True), 'shown as online while closed'
send('band app mein BG1'); end = time.time() + 15
while time.time() < end and not find('Delivered', True): time.sleep(.5)
assert find('Delivered', True), 'one tick only: ' + str(words()); assert 'Ready for new messages' in adb('dumpsys', 'notification', '--noredact'); shot('background'); assert 'BG1' in adb('dumpsys', 'notification', '--noredact'), 'no notification'; ok('two ticks and a notification while the app is closed')
adb('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(20)
def work(): return sum(int(x) for x in adb('cat', f"/proc/{adb('pidof', B).strip()}/stat").rsplit(')', 1)[1].split()[11:13])
one = work(); time.sleep(60); used = (work() - one) / 100; print(f'closed app, processor time in one minute: {used} s'); assert used < 1.5, f'busy in the background: {used} s a minute'; ok('the closed app stays connected and quiet')

# --- notification: photo, and no text when it is switched off
def note(): return ''.join(x for x in adb('dumpsys', 'notification', '--noredact').split('NotificationRecord(')[1:] if f'pkg={B} ' in x[:300] and 'channel=messages' in x)
def until_note(t, sec=30):
    end = time.time() + sec
    while time.time() < end:
        if t in note(): return note()
        time.sleep(1)
    raise AssertionError(f'{t} not in the notification: ' + note()[:1500])
def text_switch():
    home(B); tap(wait('Settings', exact=True)); tap(still(lambda: wait('Notifications'))); b = still(lambda: wait('Message text in notifications')); y = (b[1] + b[3]) // 2 + 20; tap([w - 130, y, w - 90, y + 20]); time.sleep(1); shot('textswitch'); adb('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(1)
home(B); adb('input', 'keyevent', 'KEYCODE_HOME'); chat(A, 'Bilal'); send('dikhao NOTE1'); n = until_note('NOTE1'); assert re.search(r'largeIcon=.*typ=BITMAP', n), 'no photo: ' + n[:6000]; adb('cmd', 'statusbar', 'expand-notifications'); time.sleep(2); shot('notephoto'); adb('cmd', 'statusbar', 'collapse'); ok('notification with the photo of the person')
text_switch(); n = note(); assert 'NOTE1' not in n, 'old text stayed: ' + n[:6000]
chat(A, 'Bilal'); send('chupao NOTE2'); time.sleep(6); n = until_note('new message'); assert 'NOTE2' not in n and 'NOTE1' not in n, 'text is shown: ' + n[:6000]; adb('cmd', 'statusbar', 'expand-notifications'); time.sleep(2); shot('notehidden'); adb('cmd', 'statusbar', 'collapse'); ok('text switched off: name and photo only, also for older messages')
text_switch(); until_note('NOTE2'); assert 'shortcut=null' not in note().split('publicVersion')[0], 'not a conversation'; adb('am', 'force-stop', B); chat(B, 'Ali'); wait('NOTE2')

# --- blocked: one tick, nothing arrives, no hint; it goes on after unblocking
chat(A, 'Bilal'); tap(still(lambda: wait('Bilal_Lahore'))); tap(scroll_to('Block Bilal')); tap(still(lambda: wait('Block', exact=True))); wait('You blocked Bilal_Lahore'); wait('Tap to unblock'); assert not find('Hold to record'), 'can still write'; shot('blocked')
chat(B, 'Ali'); send('block BLK1'); time.sleep(6); assert find('Sent', True) and not find('Not sent'), 'the blocked person is told: ' + str(words()); shot('blockedother'); start(A); time.sleep(2); assert not find('BLK1'), 'a blocked message arrived'
tap(wait('Tap to unblock')); wait('Hold to record'); start(B); send('ab BLK2'); start(A); wait('BLK2', 40); assert not find('BLK1'); ok('blocked: one tick, nothing arrives; writing works again after unblocking')

# --- the phone's database from version 0.5.1 is taken over with all messages
if 'sqlite3' in adb('which', 'sqlite3', check=False):
    chat(A, 'Bilal'); wait('BLK2'); adb('am', 'force-stop', A); time.sleep(1)
    def q(x): return sh('adb', 'shell', f"run-as {A} sqlite3 databases/mehar-chat.db '{x}'", check=False).strip()
    print('before', q('PRAGMA user_version; SELECT count(*) FROM messages')); print(q('ALTER TABLE messages DROP COLUMN played; DROP TABLE played; PRAGMA user_version=3')); v = q('PRAGMA user_version')
    if v == '3': adb('logcat', '-c'); chat(A, 'Bilal'); wait('BLK2'); no_crash('database update'); assert q('PRAGMA user_version') == '4', 'not updated'; print('after', q('SELECT count(*) FROM messages')); ok('database of 0.5.1 updated, messages kept')
    else: print('SKIP database update: cannot go back on this Android', v)

# --- special privacy: online hidden, last seen shown
sh(*CLI, 'special', '+923001110001', 'on'); adb('am', 'force-stop', A); home(A); tap(wait('Settings', exact=True)); tap(still(lambda: wait('Privacy'))); wait('Special privacy', 20); tap(still(lambda: wait('Show when I am online'))); shot('special')
l = [b4 for t, d, c4, b4 in nodes() if 'online' in t and 'Show' in t]; y = (l[0][1] + l[0][3]) // 2; tap([w - 130, y, w - 90, y + 20]); time.sleep(2)
assert sql("SELECT online_visible || last_seen_visible FROM user_settings s JOIN users u ON u.id = s.user_id WHERE phone = '+923001110001'") == 'nobodychats', 'switch did nothing'; shot('special2'); ok('special privacy: online hidden, last seen kept')
sh(*CLI, 'special', '+923001110001', 'off'); chat(B, 'Ali')

# --- swipe to reply, jump to the original
send('Hisab bhej do'); adb('am', 'force-stop', A); chat(A, 'Bilal'); b = still(lambda: wait('Hisab bhej do')); y = (b[1] + b[3]) // 2; adb('input', 'swipe', str(b[0] + 40), str(y), str(b[0] + 520), str(y), '350'); wait('Cancel reply'); send('bhej diya REPLY1'); start(B); wait('REPLY1', 30); shot('quote'); assert sum('Hisab bhej do' in t for t in words()) >= 1; tap(still(lambda: wait('Go to message') if find('Go to message') else [b2 for t, d, _, b2 in nodes() if 'Hisab bhej do' in t][-1])); time.sleep(4); no_crash('jump'); shot('afterjump')
b = [b2 for t, d, _, b2 in nodes() if 'Hisab bhej do' in t and b2[0] > w * .4][0]; sh('sh', '-c', 'adb exec-out screencap -p > j.png'); px = lambda x: sh('convert', 'j.png', '-format', f'%[pixel:p{{{x},{(b[1] + b[3]) // 2}}}]', 'info:').strip()
assert px(4) == px(60) == px(w // 3), f'still highlighted: {px(4)} {px(60)} {px(w // 3)}'; ok('swipe to reply; the highlight goes away again')

# --- photo from the chat list, and search inside a chat
home(A); shot('chatlist'); tap(wait('Unread', exact=True)); time.sleep(1); tap(wait('All', exact=True)); tap(wait('Search', exact=True)); write('Search chats', 'Bilal'); wait('Bilal_Lahore'); shot('listsearch'); hide(); tap(wait('Close search')); ok('search field and filters in the chat list')
home(A); b = wait('Bilal_Lahore'); tap([b[0] - 150, b[1], b[0] - 60, b[3] + 40] if not find('View photo') else find('View photo')); wait('Full screen'); shot('peek'); tap(still(lambda: wait('Full screen'))); time.sleep(3); shot('peekfull'); assert not find('No connection'); back(); ok('photo opened from the chat list')
tap(wait('Bilal_Lahore')); tap(still(lambda: wait('More options'))); shot('chatmore'); tap(still(lambda: wait('Search in chat'))); write('Search messages', 'pehla'); wait('Salam pehla'); tap(still(lambda: [b2 for t, d, _, b2 in nodes() if 'Salam pehla' in t][-1])); wait('Salam pehla'); wait('More options'); ok('search inside a chat')

# --- video
sh('ffmpeg', '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc=size=640x360:rate=25:duration=25', '-f', 'lavfi', '-i', 'sine=frequency=440:duration=25', '-c:v', 'libx264', '-profile:v', 'baseline', '-pix_fmt', 'yuv420p', '-c:a', 'aac', 'v1.mp4'); sh('adb', 'push', 'v1.mp4', '/sdcard/Movies/v1.mp4'); adb('content', 'call', '--uri', 'content://media', '--method', 'scan_volume', '--arg', 'external_primary', check=False); time.sleep(2)
start(A); tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Gallery'))); b = wait('Video taken on', 30); tap(still(lambda: b)); time.sleep(1)
for x in ('Add (1)', 'Add', 'Done'):
    if find(x): tap(find(x)); break
wait('Send to Bilal', 30); time.sleep(3); shot('videopreview'); assert not find('cannot be played'); tap(still(lambda: wait('Send', exact=True))); wait('Play video', 60); start(B); wait('Video', 60); tap(still(lambda: wait('Download', exact=True))); wait('Play video', 60); tap(wait('Play video')); time.sleep(2)
# While a video plays the screen never rests and cannot be read, so pictures are compared here.
def picture(): return subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout
def moving():
    a = picture(); time.sleep(1.2); b = picture(); open('m1.png', 'wb').write(a); open('m2.png', 'wb').write(b)
    n = subprocess.run(['compare', '-metric', 'AE', '-fuzz', '10%', 'm1.png', 'm2.png', 'null:'], capture_output=True, text=True).stderr; print('changed points', n); return float(n.split()[0]) > 3000
def bar_there(): return not re.search(r'type=statusBars[^\n]*visible=false', adb('dumpsys', 'window', 'displays') + adb('dumpsys', 'window'))
assert moving(), 'the video does not start by itself'; shot('video'); time.sleep(3); assert not bar_there(), 'buttons did not go'; assert moving(); shot('videobare')
middle = [w // 2 - 5, h // 2 - 5, w // 2 + 5, h // 2 + 5]; tap([w // 2 - 5, h // 3, w // 2 + 5, h // 3 + 10]); shot('videobars'); adb('input', 'tap', str(w // 2), str(h // 2)); time.sleep(1); wait('Video stopped', 15); wait('Play', 5, True); wait('Reply'); shot('videopaused'); assert not moving(); ok('video starts by itself, buttons go and come back, pause works')
adb('input', 'swipe', str(w // 6), str(h // 3), str(w * 5 // 6), str(h // 3), '250'); time.sleep(2); wait('Photo', 15); assert not find('Video stopped'); shot('swiped'); adb('input', 'swipe', str(w * 5 // 6), str(h // 3), str(w // 6), str(h // 3), '250'); time.sleep(3); assert moving(), 'the video does not start after swiping'; no_crash('video'); back(); wait('More options'); ok('swipe to the photo and back; the video starts again')

# --- audio file
import struct, math; pcm = b''.join(struct.pack('<h', int(9000 * math.sin(i / 8))) for i in range(24000)); open('awaz.wav', 'wb').write(b'RIFF' + struct.pack('<I', 36 + len(pcm)) + b'WAVEfmt ' + struct.pack('<IHHIIHH', 16, 1, 1, 8000, 16000, 2, 16) + b'data' + struct.pack('<I', len(pcm)) + pcm)
sh('adb', 'push', 'awaz.wav', '/sdcard/Download/awaz.wav'); adb('content', 'call', '--uri', 'content://media', '--method', 'scan_volume', '--arg', 'external_primary', check=False)
start(A); tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Audio', exact=True))); time.sleep(2)
if not find('awaz'): tap(wait('Show roots')); time.sleep(1); tap(still(lambda: [b2 for t, d, _, b2 in nodes() if t == 'Downloads'][-1]))
tap(still(lambda: wait('awaz.wav', 30, True))); time.sleep(1)
if find('SELECT') or find('Select', True): tap(find('SELECT') or find('Select', True))
wait('Send to Bilal', 30); tap(still(lambda: wait('Send', exact=True))); wait('awaz.wav', 30); start(B); wait('awaz.wav', 60); tap(still(lambda: wait('Download', exact=True))); time.sleep(3); l = [b2 for t, d, _, b2 in nodes() if d == 'Play']; tap(l[-1]); time.sleep(1); shot('audio'); no_crash('audio'); ok('audio file sent, downloaded and played')

# --- voice: lock, listen before sending
start(A); b = still(lambda: wait('Hold to record')); x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2; n = int(sql('SELECT count(*) FROM messages')); adb('input', 'swipe', str(x), str(y), str(x), str(y - 450), '1200'); time.sleep(2); wait('Stop and listen'); shot('locked'); tap(wait('Stop and listen')); tap(still(lambda: wait('Listen'))); time.sleep(1); tap(still(lambda: wait('Send voice message'))); time.sleep(4); assert int(sql('SELECT count(*) FROM messages')) == n + 1; ok('voice: locked, listened to, sent')

# --- camera
start(A); tap(still(lambda: wait('Take photo'))); time.sleep(6)
for _ in range(4):
    for x in ('While using', 'Allow', 'NEXT', 'Next', 'GOT IT', 'Got it', 'OK'):
        if find(x, True) or find(x) and x == 'While using': tap(find(x, True) or find(x)); time.sleep(1); break
s = find('Shutter') or find('Take photo', True) or find('shutter'); shot('camera')
if not s: print('SKIP camera: this emulator has no camera app that can be pressed: ' + str(words())[:300]); adb('am', 'force-stop', 'com.android.camera2')
else:
    tap(s); time.sleep(4); tap(find('Done') or find('OK') or wait('Done')); wait('Send to Bilal', 30); tap(still(lambda: wait('Send', exact=True))); ticked(); ok('photo from the camera')

# --- current location
sh('adb', 'emu', 'geo', 'fix', '74.3587', '31.5204', check=False); start(A); tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Location'))); tap(still(lambda: wait('Send my current location'))); time.sleep(2)
for _ in range(4): sh('adb', 'emu', 'geo', 'fix', '74.3587', '31.5204', check=False); time.sleep(3)
if find('not found') or find('Send my current location'): shot('nogps'); print('SKIP current location: ' + str(words())[:300]); back()
else: wait('31.5', 20); ok('current location')

# --- app lock with the phone's own PIN
adb('locksettings', 'set-pin', '2468')
try:
    home(B); tap(wait('Settings', exact=True)); tap(still(lambda: wait('Privacy'))); tap(scroll_to('App lock')); tap(still(lambda: wait('Immediately'))); time.sleep(1); adb('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(2); start(B); time.sleep(3); shot('lock'); assert not find('Blocked contacts') and not find('Read receipts'), 'not locked: ' + str(words())
    adb('input', 'text', '2468'); adb('input', 'keyevent', '66'); wait('Privacy', 30); assert not find('is locked'); ok('app lock: hidden until the phone PIN is entered, then the same page')
    tap(scroll_to('App lock')); tap(still(lambda: wait('Off', exact=True)))
finally: adb('locksettings', 'clear', '--old', '2468')

# --- crash report: asked, then sent, without any message in it
adb('am', 'crash', B); time.sleep(3); adb('logcat', '-c', check=False); start(B); wait('had a problem', 30); shot('crash'); tap(still(lambda: wait('Send report'))); time.sleep(3); assert sql('SELECT count(*) FROM crash_reports') == '1'; t = sql('SELECT trace FROM crash_reports'); assert 'CRASH' in t and 'SECRET' not in t and '+92' not in t; ok('crash report reaches the server')

# --- place from the map
chat(A, 'Bilal'); tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Location'))); wait('Send the place'); time.sleep(5); shot('map'); tap(wait('Send the place')); wait('Open in maps', 40); chat(B, 'Ali'); wait('Open in maps', 40); shot('place'); ok('location sent and shown')

# --- forward, delete for everyone, delete chat, unread mark
chat(A, 'Bilal'); send('aage bhejo FWD1'); b = still(lambda: wait('FWD1')); long(b); tap(still(lambda: wait('Forward', exact=True))); wait('Forward to'); tap(still(lambda: wait('Bilal_Lahore'))); tap(wait('Send (1)')); chat(B, 'Ali'); wait('Forwarded', 30); ok('forward')
start(A); b = [x for x in nodes() if 'FWD1' in x[0]][-1][3]; long(b); tap(still(lambda: wait('Delete', exact=True))); tap(still(lambda: wait('Delete for everyone'))); wait('You deleted this message'); start(B); wait('This message was deleted', 30); ok('delete for everyone')
home(B); long(wait('Ali')); tap(still(lambda: wait('Mark as unread'))); time.sleep(3); assert sql('SELECT count(*) FROM conversation_members WHERE marked_unread') == '1'; long(wait('Ali')); shot('chatmenu'); tap(still(lambda: wait('Delete chat'))); wait('keeps their copy'); tap(still(lambda: [b3 for t, d, _, b3 in nodes() if t == 'Delete chat'][-1])); wait('No chats yet', 20); chat(A, 'Bilal'); wait('FWD1'); ok('delete chat removes only my copy')

# --- the same account on a cleared phone: number and password, no code
adb('pm', 'clear', B); adb('pm', 'grant', B, 'android.permission.POST_NOTIFICATIONS'); start(B); write('Mobile number', '03001110002'); write('Password', 'galat12345'); hide(); tap(still(lambda: [b4 for t, d, _, b4 in nodes() if t == 'Sign in'][-1])); wait('Wrong number or password')
b = [x for x in nodes() if 'EditText' in x[2]][-1][3]; tap(b); adb('input', 'keyevent', 'KEYCODE_MOVE_END'); adb('input', 'keyevent', *['67'] * 12); adb('input', 'text', PW); hide(); tap(still(lambda: [b4 for t, d, _, b4 in nodes() if t == 'Sign in'][-1])); wait('Settings', 60, True); ok('sign in on a new phone with number and password')
start(A); send('naye phone par SECRET8'); ticked(); start(B); wait('SECRET8', 60); ok('and messages reach it')

# --- a new person asks for a code; the inviter approves on the phone; nothing happens on the server's command line
adb('pm', 'clear', B); adb('pm', 'grant', B, 'android.permission.POST_NOTIFICATIONS', check=False); start(B); tap(wait('Create new account')); write('Mobile number', '03007770001'); write('Your name', 'Nayi'); hide(); tap(still(lambda: wait('Get code'))); wait('Request sent'); shot('request')
home(A); tap(wait('Settings', exact=True)); tap(still(lambda: wait('Invite people'))); wait('Nayi', 30); shot('asked'); tap(wait('Send code')); time.sleep(4)
if not six(): back()
code = six(); assert code, str(words()); shot('codesent'); back()
start(B); b = [x for x in nodes() if 'EditText' in x[2]][-1][3]; tap(b); adb('input', 'text', code); wait('Choose a password'); pins(PW2); wait('No chats yet', 60); ok('new account: request, approval on the phone, code, password')
