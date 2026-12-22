#!/usr/bin/env python3
"""Drives two separately installed copies of the app on an emulator against the real server, by touching the screen.
The second copy is the optimised (R8) build. This finds broken builds early; it does not replace the test on two real phones."""
import base64, os, re, subprocess, sys, time, xml.etree.ElementTree as ET
A, B, ACT = 'com.mehar.chat.debug', 'com.mehar.chat.perf', 'com.mehar.chat.app.MainActivity'
CLI = os.environ['CLI'].split()
def sh(*a, check=True): return subprocess.run(a, check=check, capture_output=True, text=True).stdout
def adb(*a, check=True): return sh('adb', 'shell', *a, check=check)
def nodes():
    for _ in range(5):
        if 'dumped' in adb('uiautomator', 'dump', '/sdcard/u.xml', check=False):
            try: return [(n.get('text') or '', n.get('content-desc') or '', n.get('class') or '', [int(x) for x in re.findall(r'\d+', n.get('bounds'))]) for n in ET.fromstring(adb('cat', '/sdcard/u.xml')).iter('node')]
            except ET.ParseError: pass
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
    shot('missing'); raise SystemExit(f'NOT FOUND on screen: {s!r}\nscreen: {words()}\n' + sh('adb', 'logcat', '-d', '-s', 'AndroidRuntime:E', check=False)[-5000:])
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
def start(p): adb('am', 'start', '-W', '-n', f'{p}/{ACT}'); time.sleep(1.5)
def shot(name):
    raw = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout; open(f'{name}.png', 'wb').write(raw)
    subprocess.run(['convert', f'{name}.png', '-resize', '330x', '-quality', '60', f'{name}.jpg']); print(f'SHOT {name} ' + base64.b64encode(open(f'{name}.jpg', 'rb').read()).decode(), flush=True)
def ok(s): print('PASS', s, flush=True)
def person(phone, name): return re.search(r"code: '([^']+)'", sh(*CLI, 'create-user', phone, name))[1]

def activate(p, phone, code):
    adb('pm', 'grant', p, 'android.permission.POST_NOTIFICATIONS', check=False); start(p); wait('Activate your account')
    if p == A: shot('activation')
    write('Mobile number', phone); write('Activation code', code.replace('-', '')); write('New PIN', '739154'); back(); write('PIN again', '739154'); back()
    tap(wait('Activate', exact=True)); wait('No chats yet', 60)

w, h = map(int, re.search(r'(\d+)x(\d+)', adb('wm', 'size')).groups()); adb('settings', 'put', 'secure', 'show_ime_with_hard_keyboard', '0')
ca, cb = person('+923001110001', 'Ali'), person('+923001110002', 'Bilal')
activate(A, '03001110001', ca); ok('debug build: activation, Keystore, Olm keys')
activate(B, '03001110002', cb); ok('optimised build: activation')
start(A); tap(wait('New chat')); write('Mobile number', '03001110002'); tap(wait('Start chat')); wait('Bilal')
def field():
    end = time.time() + 20
    while time.time() < end:
        l = [b for x, _, c, b in nodes() if 'EditText' in c]
        if l and find('Back', True): return l[-1]
        time.sleep(.5)
    shot('missing'); raise SystemExit('chat is not open: ' + str(words()))
def send(t): typein(field, t); tap(still(lambda: wait('Send', exact=True)))
send('Salam SECRET1'); wait('Salam SECRET1'); wait('Sent', exact=True); ok('message sent, one tick')
start(B); wait('Salam SECRET1'); shot('list'); ok('received and decrypted by the other install'); tap(wait('Ali')); wait('Salam SECRET1'); time.sleep(2); send('Walaikum SECRET2'); wait('Sent', exact=True)
start(A); wait('Walaikum SECRET2'); wait('Read', exact=True); shot('chat'); ok('reply received, blue ticks')
adb('am', 'force-stop', B); send('app band hai SECRET3'); wait('Sent', exact=True); start(B); wait('SECRET3'); ok('message waited for a closed app')
start(A); adb('svc', 'wifi', 'disable'); adb('svc', 'data', 'disable'); time.sleep(3); send('offline SECRET4'); wait('Waiting', exact=True); ok('offline message is kept, clock shown')
adb('am', 'force-stop', A); adb('svc', 'wifi', 'enable'); adb('svc', 'data', 'enable'); time.sleep(6); start(A); tap(wait('Bilal')); wait('SECRET4')
end = time.time() + 90
while time.time() < end and find('Waiting', True): time.sleep(2)
assert not find('Waiting', True), 'offline message was never sent'; ok('sent after restart and reconnection')
start(B); wait('SECRET4', 40); ok('and received once: ' + str(sum('SECRET4' in t for t, *_ in nodes())))
start(A); tap(wait('Bilal')); wait('Verify Bilal'); time.sleep(2); shot('verify'); mine = [t for t in words() if re.fullmatch(r'([0-9A-F]{4} ){15}[0-9A-F]{4}', t)]; back()
assert len(mine) == 2, mine; ok('verification screen shows both keys')
adb('cmd', 'uimode', 'night', 'yes'); time.sleep(2); shot('dark'); adb('cmd', 'uimode', 'night', 'no')
dump = sh('pg_dump', '--inserts', os.environ['DATABASE_URL']); assert 'SECRET' not in dump and not any(f'SECRET{i}'.encode().hex() in dump for i in range(1, 5)); ok('server database holds no message text')
crash = sh('adb', 'logcat', '-d', '-s', 'AndroidRuntime:E', check=False); assert 'FATAL' not in crash, crash; ok('no crash')
adb('logcat', '-c', check=False); adb('am', 'start', '-n', f'{B}/com.mehar.chat.perf.PerfActivity', '--ez', 'auto', 'true')
end = time.time() + 900
while time.time() < end:
    log = sh('adb', 'logcat', '-d', '-v', 'raw', '-s', 'MEHAR_PERF:I'); err = sh('adb', 'logcat', '-d', '-s', 'AndroidRuntime:E', check=False)
    if 'DONE' in log or 'FATAL' in err: break
    time.sleep(5)
print('PERF (emulator, not a phone)\n' + log + ('' if 'FATAL' not in err else err)); shot('perf')
assert 'DONE' in log and 'BAD' not in log and 'ENCRYPTION FAILED' not in log, 'performance test did not finish'
print('ALL PASSED')
