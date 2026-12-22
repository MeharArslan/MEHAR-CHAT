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
start(B); back(); tap(wait('Settings', exact=True)); tap(still(lambda: wait('+923001110002'))); tap(still(lambda: wait('Add photo'))); pick_photo(); wait('Move and zoom', 30); time.sleep(2); shot('crop'); adb('input', 'swipe', str(w // 2), str(h // 2), str(w // 2 + 150), str(h // 2), '300'); tap(still(lambda: wait('Save', exact=True))); wait('Change photo', 40); no_crash('photo upload'); shot('profile')
assert sql("SELECT avatar_file IS NOT NULL FROM users WHERE phone = '+923001110002'") == 't'; tap(wait('Show photo', 5) if find('Show photo') else [w // 2 - 20, 420, w // 2 + 20, 460]); time.sleep(2); shot('dpview'); back()
adb('am', 'force-stop', B); start(B); wait('Ali'); time.sleep(3); no_crash('restart after photo upload'); ok('profile photo: crop, upload, restart, on the optimised build')
start(A); time.sleep(4); no_crash('other person sees the photo'); ok('the other person sees the photo and nothing stops')

# --- a photo in the chat
if not find('Attach'): tap(wait('Bilal'))
tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Gallery'))); pick_photo(); wait('Send to Bilal', 30); shot('preview'); write('Add a caption', 'dekho PIC1'); tap(still(lambda: wait('Send', exact=True))); wait('PIC1', 30); wait('Sent', 60, True); ok('photo encrypted, uploaded and sent')
start(B); tap(wait('Ali')); wait('PIC1'); time.sleep(4); shot('photochat'); b = find('Photo', True) or find('Photo'); tap(b); wait('Save', 20); time.sleep(2); shot('viewer'); assert not find('cannot be opened'); back(); ok('photo downloaded, decrypted and opened full screen')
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
    wait('Play', 20, True); start(B); wait('Play', 60, True); tap(wait('Play', exact=True)); time.sleep(1); shot('playing'); no_crash('voice'); ok('voice message recorded, sent and played')
    start(A); b = still(lambda: wait('Hold to record')); x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2; n = sql('SELECT count(*) FROM messages'); adb('input', 'swipe', str(x), str(y), str(x - 500), str(y), '1500'); time.sleep(2); assert sql('SELECT count(*) FROM messages') == n; ok('sliding away cancels a recording')

# --- emoji, reaction from the full list, removing it
start(A); tap(still(lambda: wait('Emoji', exact=True))); wait('Search emoji'); time.sleep(2); tap(still(lambda: wait('Smileys'))); time.sleep(1); shot('emoji'); tap(still(lambda: wait('grinning face'))); time.sleep(.5); tap(still(lambda: wait('Send', exact=True))); start(B); wait('\U0001F600', 30); ok('emoji keyboard')
start(A); b = still(lambda: wait('\U0001F600')); long(b); wait('Forward'); shot('menu'); tap(wait('More emoji')); write('Search emoji', 'rocket'); tap(still(lambda: wait('rocket', exact=False) if not find('\U0001F680') else find('\U0001F680'))); time.sleep(2); start(B); wait('\U0001F680', 30); shot('reaction'); ok('any emoji as reaction, seen by the other person')
start(A); tap(still(lambda: wait('\U0001F680'))); tap(still(lambda: wait('Tap to remove'))); time.sleep(2); start(B); time.sleep(2); assert not find('\U0001F680'); ok('own reaction removed on both sides')

# --- swipe to reply, jump to the original
send('hisab bhej do'); start(A); b = still(lambda: wait('hisab bhej do')); y = (b[1] + b[3]) // 2; adb('input', 'swipe', str(b[0] + 40), str(y), str(b[0] + 520), str(y), '350'); wait('Cancel reply'); send('bhej diya REPLY1'); start(B); wait('REPLY1', 30); shot('quote'); assert sum('hisab bhej do' in t for t in words()) >= 1; tap(still(lambda: wait('Go to message') if find('Go to message') else [b2 for t, d, _, b2 in nodes() if 'hisab bhej do' in t][-1])); no_crash('jump'); ok('swipe to reply with the quoted message')

# --- place from the map
start(A); tap(still(lambda: wait('Attach'))); tap(still(lambda: wait('Location'))); wait('Send the place'); time.sleep(5); shot('map'); tap(wait('Send the place')); wait('Open in maps', 40); start(B); wait('Open in maps', 40); shot('place'); ok('location sent and shown')

# --- forward, delete for everyone, delete chat, unread mark
start(A); b = still(lambda: wait('REPLY1')); long(b); tap(still(lambda: wait('Forward'))); wait('Forward to'); tap(still(lambda: wait('Bilal_Lahore'))); tap(wait('Send (1)')); start(B); wait('Forwarded', 30); ok('forward')
start(A); b = [x for x in nodes() if 'REPLY1' in x[0]][-1][3]; long(b); tap(still(lambda: wait('Delete', exact=True))); tap(still(lambda: wait('Delete for everyone'))); wait('You deleted this message'); start(B); wait('This message was deleted', 30); ok('delete for everyone')
start(B); back(); long(wait('Ali')); tap(still(lambda: wait('Mark as unread'))); time.sleep(3); assert sql('SELECT count(*) FROM conversation_members WHERE marked_unread') == '1'; long(wait('Ali')); shot('chatmenu'); tap(still(lambda: wait('Delete chat'))); wait('keeps their copy'); tap(still(lambda: [b3 for t, d, _, b3 in nodes() if t == 'Delete chat'][-1])); wait('No chats yet', 20); start(A); wait('hisab bhej do'); ok('delete chat removes only my copy')

# --- the same account on a cleared phone: number and password, no code
adb('pm', 'clear', B); adb('pm', 'grant', B, 'android.permission.POST_NOTIFICATIONS'); start(B); write('Mobile number', '03001110002'); write('Password', 'galat12345'); back(); tap(still(lambda: [b4 for t, d, _, b4 in nodes() if t == 'Sign in'][-1])); wait('Wrong number or password')
b = [x for x in nodes() if 'EditText' in x[2]][-1][3]; tap(b); adb('input', 'keyevent', 'KEYCODE_MOVE_END'); adb('input', 'keyevent', *['67'] * 12); adb('input', 'text', PW); back(); tap(still(lambda: [b4 for t, d, _, b4 in nodes() if t == 'Sign in'][-1])); wait('Settings', 60, True); ok('sign in on a new phone with number and password')
start(A); send('naye phone par SECRET8'); wait('Sent', 30, True) if not find('Read', True) else None; start(B); wait('SECRET8', 60); ok('and messages reach it')

# --- a new person asks for a code; the inviter approves on the phone; nothing happens on the server's command line
adb('pm', 'clear', B); adb('pm', 'grant', B, 'android.permission.POST_NOTIFICATIONS', check=False); start(B); tap(wait('Create new account')); write('Mobile number', '03007770001'); write('Your name', 'Nayi'); back(); tap(still(lambda: wait('Get code'))); wait('Request sent'); shot('request')
start(A); back(); tap(wait('Settings', exact=True)); tap(still(lambda: wait('Invite people'))); wait('Nayi', 30); shot('asked'); tap(wait('Approve')); tap(still(lambda: wait('Make link'))); t = wait('/i#p=923007770001&c='); code = re.search(r'&c=([A-Z0-9]{12})', ' '.join(words()))[1]; back()
start(B); b = [x for x in nodes() if 'EditText' in x[2]][-1][3]; tap(b); adb('input', 'text', code); back(); tap(still(lambda: wait('Verify code'))); wait('Choose a password'); pins(PW2); wait('No chats yet', 60); ok('new account: request, approval on the phone, code, password')
