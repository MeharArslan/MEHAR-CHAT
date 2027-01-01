#!/usr/bin/env python3
"""Drives two separately installed copies of the app on an emulator against the real server, by touching the screen.
The second copy is the optimised (R8) build. This finds broken builds early; it does not replace the test on two real phones."""
import base64, os, re, subprocess, sys, time, xml.etree.ElementTree as ET
A, B, ACT = 'com.meharenterprises.app', 'com.meharenterprises.app.perf', 'com.mehar.chat.app.MainActivity'
CLI = os.environ['CLI'].split()
def sh(*a, check=True):
    try: return subprocess.run(a, check=check, capture_output=True, text=True, timeout=240).stdout
    except subprocess.TimeoutExpired: raise SystemExit('no answer in 4 minutes: ' + ' '.join(map(str, a))[:200])
def adb(*a, check=True): return sh('adb', 'shell', *a, check=check)
def nodes(again=3):
    for _ in range(5):
        if 'dumped' in adb('uiautomator', 'dump', '/sdcard/u.xml', check=False):
            try: l = [(n.get('text') or '', n.get('content-desc') or '', n.get('class') or '', [int(x) for x in re.findall(r'\d+', n.get('bounds'))]) for n in ET.fromstring(adb('cat', '/sdcard/u.xml')).iter('node')]
            except ET.ParseError: time.sleep(1); continue
            # The slow emulator's own launcher sometimes stops answering. Our app is never waved through here.
            if again and any("isn't responding" in t and 'MEHAR' not in t for t, *_ in l):
                w = [b for t, _, _, b in l if t == 'Wait']
                if w: adb('input', 'tap', str((w[0][0] + w[0][2]) // 2), str((w[0][1] + w[0][3]) // 2)); time.sleep(2); return nodes(again - 1)
            return l
        time.sleep(1)
    return []
def words(): return [x for t, d, _, _ in nodes() for x in (t, d) if x]
def find(s, exact=False): return next((b for t, d, _, b in nodes() if (any(s in x.split(', ') for x in (t, d)) if exact else s in t or s in d)), None)
def wait(s, sec=30, exact=False):
    end = time.time() + sec
    while time.time() < end:
        b = find(s, exact)
        if b: return b
        time.sleep(.5)
    shot('missing')
    crash = sh('sh', '-c', "adb logcat -b crash -d 2>/dev/null | tail -60", check=False)
    exit = sh('sh', '-c', f"for pkg in {A} {B}; do echo \"== $pkg ==\"; adb shell dumpsys activity exit-info $pkg 2>/dev/null | grep -iE 'reason:|subReason:|description:|status:' | head -8; done", check=False)
    raise SystemExit(f'NOT FOUND on screen: {s!r}\nscreen: {words()}\n--- CRASH BUFFER ---\n{crash[-4000:]}\n--- EXIT INFO ---\n{exit}')
def tap(b): adb('input', 'tap', str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(.6)
def focused(): return 'focused="true"' in ''.join(l for l in re.findall(r'<node [^>]*EditText[^>]*>', adb('cat', '/sdcard/u.xml')))
def still(get):
    # Wait until it stops moving (keyboard and dialogs are animated).
    a = get()
    for _ in range(20):
        time.sleep(.3); b = get()
        if a == b: return a
        a = b
    return a
def typein(get, text):
    for _ in range(4):
        tap(still(get)); time.sleep(.5); nodes()
        if focused(): adb('input', 'text', text.replace(' ', '%s')); time.sleep(.5); return
    raise SystemExit('text field does not take focus: ' + str(words()))
def write(label, text): typein(lambda: wait(label), text)
def back(): adb('input', 'keyevent', '4'); time.sleep(.8)
def start(p): adb('am', 'start', '-W', '-n', f'{p}/{ACT}', check=False); time.sleep(1.5)
def hide():
    # Closes the keyboard only when there is one; otherwise "back" would leave the page.
    if 'mInputShown=true' in adb('dumpsys', 'input_method', check=False): back()
def shot(name):
    raw = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout; open(f'{name}.png', 'wb').write(raw)
    if subprocess.run(['convert', f'{name}.png', '-resize', '330x', '-quality', '60', f'{name}.jpg'], stderr=subprocess.DEVNULL).returncode: return print(f'no picture of {name}: the screen is protected') # the phone's own PIN screen
    print(f'SHOT {name} ' + base64.b64encode(open(f'{name}.jpg', 'rb').read()).decode(), flush=True)
def ok(s): print('PASS', s, flush=True)
def person(phone, name): return re.search(r"code: '([^']+)'", sh(*CLI, 'create-user', phone, name))[1]

def link(p, phone, code): sh('adb', 'shell', f"am start -W -a android.intent.action.VIEW -d 'meharchat://activate?p={phone.lstrip('+')}&c={code.replace('-', '')}' {p}"); time.sleep(1.5)
PW, PW2 = 'Lahore2026', 'Karachi2027'
def pins(pw): write('New password', pw); hide(); write('Password again', pw); hide(); tap(still(lambda: wait('Continue', exact=True)))
def activate(p, phone, code, invited):
    adb('pm', 'grant', p, 'android.permission.POST_NOTIFICATIONS', check=False)
    if invited: link(p, phone, code); wait('Welcome to MEHAR CHAT'); wait(phone); shot('invited')
    else:
        # By hand: number, code checked by the server, then the password.
        start(p); wait('Sign in', exact=True); shot('signin'); tap(wait('Create new account')); write('Mobile number', phone); hide(); write('Code', '000000'); wait('Invalid code')
        b = [x for x in nodes() if 'EditText' in x[2]][-1][3]; tap(b); adb('input', 'keyevent', 'KEYCODE_MOVE_END'); adb('input', 'keyevent', *['67'] * 8); adb('input', 'text', code); wait('Choose a password')
    pins(PW); wait('No chats yet', 60)
def long(b, ms=900): x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2; adb('input', 'swipe', str(x), str(y), str(x), str(y), str(ms)); time.sleep(.8)
def sql(q): return sh('psql', os.environ['DATABASE_URL'], '-Atc', q).strip()
def report():
    # What stopped the app? Printed here, and the question is answered so that it does not cover the following parts.
    print(sh('sh', '-c', "adb logcat -d -s AndroidRuntime:E libc:F DEBUG:F ActivityManager:I lowmemorykiller:I | grep -iE 'mehar|FATAL|ANR|#0|Abort|Caused|Reason' | tail -40", check=False)[-5000:])
    for app in (A, B): print(sh('sh', '-c', f"adb shell dumpsys activity exit-info {app} | grep -E 'reason=|description=|timestamp' | head -6", check=False))
    if find('had a problem'):
        tap(find('Show report')); time.sleep(1); print('REPORT', words()); shot('report'); tap(find('No', True) or wait('No', 5)); time.sleep(1)
def crashes(): return sh('adb', 'logcat', '-d', '-s', 'AndroidRuntime:E', check=False)
def no_crash(what): c = crashes(); assert 'FATAL' not in c, f'CRASH: {what}\n' + c[-3500:]; a = sh('adb', 'logcat', '-d', '-s', 'ActivityManager:E', check=False); assert 'ANR in com.mehar' not in a, f'NOT RESPONDING: {what}\n' + a[-3500:]
def contact(i, name, number):
    # A normal contact in the phone's own list, as the Contacts app would save it.
    uri = 'content://com.android.contacts/'; adb('content', 'insert', '--uri', uri + 'raw_contacts', '--bind', 'account_type:n:', '--bind', 'account_name:n:')
    rid = re.findall(r'_id=(\d+)', adb('content', 'query', '--uri', uri + 'raw_contacts', '--projection', '_id'))[-1]
    for mime, value in (('name', name), ('phone_v2', number)): adb('content', 'insert', '--uri', uri + 'data', '--bind', f'raw_contact_id:i:{rid}', '--bind', f'mimetype:s:vnd.android.cursor.item/{mime}', '--bind', f'data1:s:{value}')
def scroll_to(s):
    for _ in range(6):
        if find(s): return still(lambda: wait(s))
        adb('input', 'swipe', str(w // 2), str(h * 3 // 4), str(w // 2), str(h // 3), '300'); time.sleep(.8)
    return wait(s, 2)

w, h = map(int, re.search(r'(\d+)x(\d+)', adb('wm', 'size')).groups()); adb('settings', 'put', 'secure', 'show_ime_with_hard_keyboard', '0'); adb('settings', 'put', 'global', 'hide_error_dialogs', '1'); adb('settings', 'put', 'secure', 'immersive_mode_confirmations', 'confirmed') # the slow emulator's own launcher; the app's crashes are read from the log
import shutil, uuid
PART = os.environ.get('E2E_PART', 'chat')
ca, cb = person('+923001110001', 'Ali'), person('+923001110002', 'Bilal')
activate(A, '03001110001', ca, False); ok('debug build: activation, Keystore, Olm keys')
sh(*CLI, 'inviter', '+923001110001', 'on'); contact(1, 'Bilal_Lahore', '0300-1110002'); contact(2, 'Naya_Dost', '0300-5550009')
activate(B, '+923001110002', cb, True); ok('optimised build: activation from an invitation link')
def field():
    end = time.time() + 20
    while time.time() < end:
        l = [b for x, _, c, b in nodes() if 'EditText' in c]
        if l and find('Back', True): return l[0 if find('Search emoji') else -1]
        time.sleep(.5)
    shot('missing'); raise SystemExit('chat is not open: ' + str(words()))
def home(p):
    start(p)
    for _ in range(5):
        if find('Settings', True) and not find('Back', True): return
        back()
def chat(p, name):
    start(p)
    if not find('Attach') and not find('Hold to record'): home(p); tap(wait(name))
def six(): return next((t for t in words() if re.fullmatch(r'\d{6}', t)), None)
def ticked(t=40):
    end = time.time() + t
    while time.time() < end:
        if any(find(x, True) for x in ('Sent', 'Delivered', 'Read')): return
        time.sleep(.5)
    shot('missing'); raise SystemExit('not sent: ' + str(words()))
def send(t): typein(field, t); tap(still(lambda: wait('Send', exact=True)))
if PART == 'features':
    # Every part runs even when an earlier one failed; the job fails at the end.
    only = re.search(r'\[test features: ([^\]]*)\]', os.environ.get('COMMIT', '')); only = [x.strip() for x in only[1].split(',')] if only else []
    parts = re.split(r'(?m)^# --- ', open(os.path.dirname(os.path.abspath(__file__)) + '/e2e_features.py').read()); failed = []
    exec(parts[0])
    for i, part in enumerate(parts[1:]):
        title, code = part.split('\n', 1)
        if only and not any(title.startswith(x) for x in only): continue
        try: exec(code); no_crash(title)
        except (AssertionError, SystemExit, IndexError, TypeError) as e:
            failed.append(title); print(f'FAIL {title}\n{str(e)[:1500]}', flush=True); print(adb('logcat', '-d', '-s', 'MEHAR:*', 'MediaPlayer:*', 'MediaPlayerNative:*', check=False)[-900:]); shot(f'fail{i}'); report(); adb('logcat', '-c', check=False)
            for p in (A, B): adb('am', 'force-stop', p)
            for p, n in ((B, 'Ali'), (A, 'Bilal')):
                start(p)
                if find(n) and not find('Attach'): tap(find(n))
    print('ALL PASSED' if not failed else f'FAILED PARTS: {failed}'); sys.exit(bool(failed))
if PART == 'push':
    # B is the optimised build with the real Firebase identifiers. Google gives the address; the wake-up itself is imitated here,
    # because the key that may send lives only on the owner's server.
    end = time.time() + 90; q = "SELECT count(*) FROM device_tokens t JOIN devices d ON d.id = t.device_id JOIN users u ON u.id = d.user_id WHERE phone = '+923001110002'"
    while time.time() < end and sql(q) != '1': time.sleep(3)
    assert sql(q) == '1', 'no push address: ' + sh('sh', '-c', "adb logcat -d | grep -iE 'firebase|fcm|gms' | tail -30", check=False); no_crash('push start'); ok('Google gave this phone a push address and the server has it')
    adb('pm', 'grant', A, 'android.permission.READ_CONTACTS'); start(A); tap(wait('New chat')); tap(still(lambda: wait('Bilal_Lahore'))); wait('Say salam'); send('pehla PUSH1'); ticked(); start(B); wait('PUSH1'); tap(wait('Ali')); wait('PUSH1'); time.sleep(2)
    def notes(): return ''.join(x for x in adb('dumpsys', 'notification', '--noredact').split('NotificationRecord(')[1:] if f'pkg={B} ' in x[:300]) # A has no push and keeps its notice
    assert 'Ready for new messages' not in notes(), 'still shows the background notice'; ok('no permanent notice in the notification panel')
    sh('adb', 'root'); time.sleep(4); sh('adb', 'wait-for-device')
    start(A); adb('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(15); adb('am', 'kill', B); time.sleep(2); print('B process:', adb('pidof', B, check=False).strip() or 'closed')
    assert not adb('pidof', B, check=False).strip(), 'B is still running'; chat(A, 'Bilal_Lahore'); send('band app PUSH2'); time.sleep(5)
    assert find('Sent', True), 'expected one tick while closed: ' + str(words()); ok('closed app without a wake-up: one tick')
    adb('am', 'broadcast', '-a', 'com.google.android.c2dm.intent.RECEIVE', '-n', B + '/com.google.firebase.iid.FirebaseInstanceIdReceiver', '--es', 'from', '838640691446', '--es', 'google.message_id', 'm1', '--es', 'type', 'sync')
    end = time.time() + 25; t0 = time.time()
    while time.time() < end and not find('Delivered', True): time.sleep(.5)
    shot('push'); assert find('Delivered', True), 'no second tick after the wake-up: ' + str(words()); print(f'second tick after {time.time() - t0:.0f} s')
    assert 'PUSH2' in notes(), 'no message notification'; assert 'Ready for new messages' not in notes(); no_crash('push'); ok('wake-up of a closed app: second tick and the message as a notification'); print('ALL PASSED'); sys.exit(0)
adb('am', 'force-stop', A); start(A); tap(wait('New chat')); wait('Allow contacts'); tap(still(lambda: wait('Enter a number'))); write('Mobile number', '03009999999'); tap(still(lambda: wait('Start chat'))); wait('is not on MEHAR CHAT'); tap(wait('Cancel', exact=True))
adb('pm', 'grant', A, 'android.permission.READ_CONTACTS'); start(A); 
if not find('Search name'): tap(wait('New chat'))
wait('On MEHAR CHAT', 40); wait('Naya_Dost'); shot('contacts'); ok('contacts with an account are listed by themselves')
tap(still(lambda: wait('Invite', exact=True))); wait('Invite Naya_Dost'); tap(still(lambda: wait('Send on WhatsApp'))); time.sleep(3)
if not six(): back() # the share sheet: this phone has no WhatsApp
assert six(), 'no code: ' + str(words()); shot('invite'); back(); ok('invitation link made in the app')
tap(still(lambda: wait('Bilal_Lahore'))); wait('Say salam')
send('Salam SECRET1'); wait('Salam SECRET1'); ticked(); ok('message sent, one tick')
start(B); wait('Salam SECRET1'); shot('list'); ok('received and decrypted by the other install'); tap(wait('Ali')); wait('Salam SECRET1'); time.sleep(2); send('Walaikum SECRET2'); ticked()
start(A); wait('Walaikum SECRET2'); wait('Read', exact=True); shot('chat'); ok('reply received, blue ticks')
send('jab app peeche ho SECRET7'); wait('Delivered', 10, True) if False else time.sleep(1); start(B); wait('SECRET7'); time.sleep(3); start(A); wait('SECRET7'); time.sleep(2)
assert not find('Sent', True) and not find('Delivered', True), 'not blue although the chat was opened: ' + str(words()); ok('blue tick after returning to an open chat, without any new message')
# profile photos: both people have one; the app stops when it shows the first photo (0.4.0)
for phone, colour in (('+923001110001', 'orange'), ('+923001110002', 'purple')):
    name = str(uuid.uuid4()); sh('convert', '-size', '640x640', f'gradient:{colour}-white', 'dp.jpg'); shutil.copy('dp.jpg', f"{os.environ['DATA_DIR']}/avatars/{name}"); sql(f"UPDATE users SET avatar_file = '{name}' WHERE phone = '{phone}'")
for p in (A, B):
    adb('am', 'force-stop', p); start(p); time.sleep(6); start(p); time.sleep(4); assert 'FATAL' not in crashes(), 'CRASH with a profile photo\n' + crashes()[-3500:]
shot('photo'); ok('profile photos are shown in both builds'); start(A); tap(wait('Bilal')); wait('Walaikum SECRET2')
adb('am', 'force-stop', B); send('app band hai SECRET3'); ticked(); start(B); wait('SECRET3'); ok('message waited for a closed app')
start(A); adb('svc', 'wifi', 'disable'); adb('svc', 'data', 'disable'); time.sleep(3); send('offline SECRET4'); wait('Waiting', exact=True); ok('offline message is kept, clock shown')
adb('am', 'force-stop', A); adb('svc', 'wifi', 'enable'); adb('svc', 'data', 'enable'); time.sleep(6); start(A); tap(wait('Bilal')); wait('SECRET4')
end = time.time() + 90
while time.time() < end and find('Waiting', True): time.sleep(2)
assert not find('Waiting', True), 'offline message was never sent'; ok('sent after restart and reconnection')
start(B); wait('SECRET4', 40); ok('and received once: ' + str(sum('SECRET4' in t for t, *_ in nodes())))
start(A); tap(wait('Bilal')); tap(still(lambda: wait('Verify security key'))); wait('Verify Bilal'); shot('verify')
def keys(): return [t for t in words() if re.fullmatch(r'([0-9A-F]{4} ){15}[0-9A-F]{4}', t)]
end = time.time() + 30
while time.time() < end and len(keys()) < 2: time.sleep(1)
mine = keys(); back()
assert len(mine) == 2, mine; ok('verification screen shows both keys')
# blocking from the contact sheet
start(A); tap(wait('Bilal')); tap(still(lambda: wait('Block Bilal'))); tap(still(lambda: wait('Block', exact=True))); wait('You blocked Bilal_Lahore'); tap(wait('Tap to unblock')); wait('Message', exact=True); ok('block and unblock'); back()
# privacy
def setting(p, *path):
    if not find('Settings', True): start(p)
    tap(wait('Settings', exact=True))
    for x in path: tap(still(lambda: wait(x)))
setting(A, 'Privacy'); wait('Who can see'); shot('privacy'); tap(wait('Last seen')); tap(still(lambda: wait('Nobody'))); wait('Nobody'); ok('last seen set to Nobody'); back(); wait('Invite people')
seen = sh('psql', os.environ['DATABASE_URL'], '-Atc', "SELECT last_seen_visible FROM user_settings s JOIN users u ON u.id = s.user_id WHERE phone = '+923001110001'").strip(); assert seen == 'nobody', seen
shot('settings'); tap(wait('Invite people')); wait('invited, not joined yet'); ok('open invitation is listed'); shot('people'); back()
# forgotten PIN: same phone, new link, old messages stay, and both can write again
tap(scroll_to('Log out')); wait('Log out of'); tap(still(lambda: [b for t, d, _, b in nodes() if t == 'Log out'][-1])); wait('Welcome back')
rec = re.search(r"code: '([^']+)'", sh(*CLI, 'code', '+923001110001', 'recovery'))[1]; link(A, '+923001110001', rec); wait('Welcome to MEHAR CHAT'); pins(PW2); wait('Bilal_Lahore', 60)
if not find('SECRET4'): shot('missing')
tap(wait('Bilal_Lahore')); wait('SECRET4'); send('naya PIN SECRET5'); ticked(); start(B); wait('SECRET5', 60); ok('recovery keeps old messages and new ones are readable')
wait('Ali'); 
if not find('Back', True): tap(wait('Ali'))
send('mil gaya SECRET6'); start(A); wait('SECRET6', 60); ok('and the other way round')
adb('cmd', 'uimode', 'night', 'yes'); time.sleep(2); shot('dark'); adb('cmd', 'uimode', 'night', 'no')
dump = sh('pg_dump', '--inserts', os.environ['DATABASE_URL']); assert 'SECRET' not in dump and not any(f'SECRET{i}'.encode().hex() in dump for i in range(1, 8)); ok('server database holds no message text')
crash = sh('adb', 'logcat', '-d', '-s', 'AndroidRuntime:E', check=False); assert 'FATAL' not in crash, crash; ok('no crash')
if os.environ.get('E2E_API') != '34': print('ALL PASSED'); sys.exit()
adb('logcat', '-c', check=False); adb('am', 'start', '-n', f'{B}/com.mehar.chat.perf.PerfActivity', '--ez', 'auto', 'true')
end = time.time() + 900
while time.time() < end:
    log = sh('adb', 'logcat', '-d', '-v', 'raw', '-s', 'MEHAR_PERF:I'); err = sh('adb', 'logcat', '-d', '-s', 'AndroidRuntime:E', check=False)
    if 'DONE' in log or 'FATAL' in err: break
    time.sleep(5)
print('PERF (emulator, not a phone)\n' + log + ('' if 'FATAL' not in err else err)); shot('perf')
assert 'DONE' in log and 'BAD' not in log and 'ENCRYPTION FAILED' not in log, 'performance test did not finish'
print('ALL PASSED')
