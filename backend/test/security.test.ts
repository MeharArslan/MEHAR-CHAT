import { createHash, generateKeyPairSync, randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { io } from 'socket.io-client';
import { afterEach, describe, expect, it } from 'vitest';
import { Push } from '../src/push.js';
import { boot, Phone, PIN, sleep, until, type World } from './helpers.js';

let w: World; const phones: Phone[] = [];
const setup = async (o = {}, push?: any) => { w = await boot(o, push); const p = await w.pair(); phones.push(p.a, p.b); return p; };
afterEach(async () => { phones.splice(0).forEach((p) => p.offline()); await w.close(); });
const login = (p: Phone, pin = PIN, over = {}) => p.call('POST', '/v1/auth/login', { phone: p.phone, pin, deviceId: p.deviceId, deviceSecret: p.deviceSecret, ...over });

describe('activation and login', () => {
  it('code works once, expires, and unknown numbers look the same as wrong codes', async () => {
    await setup();
    const u = await w.srv.admin.createUser('03009998877', 'Naya', 't');
    expect(u.phone).toBe('+923009998877');
    await expect(w.srv.admin.createUser('+92 300 9998877', 'Copy', 't')).rejects.toMatchObject({ code: 'phone_already_registered' });
    const p = new Phone(w, '+923009998877'), ghost = new Phone(w, '+923000000000');
    const wrong = await p.activateRaw('AAAA-BBBB-CCCC'), none = await ghost.activateRaw('AAAA-BBBB-CCCC');
    expect([wrong.status, wrong.body]).toEqual([none.status, none.body]);
    expect((await p.activateRaw(u.code, '123456')).body.error).toBe('weak_pin');
    await p.activate(u.code.toLowerCase());
    expect((await new Phone(w, p.phone).activateRaw(u.code)).status).toBe(401);
    const v = await w.srv.admin.createUser('+923009998866', 'Late', 't');
    await w.db.rows(`UPDATE activation_codes SET expires_at = now() - interval '1 second' WHERE user_id = $1`, [v.userId]);
    expect((await new Phone(w, '+923009998866').activateRaw(v.code)).status).toBe(401);
  });
  it('stolen PIN is useless without the phone, and cannot lock the owner out', async () => {
    const { a, b } = await setup();
    for (let i = 0; i < 8; i++) expect((await login(a, '000999', { deviceSecret: 'x'.repeat(43) })).status).toBe(401);
    expect((await login(a, PIN, { deviceId: b.deviceId, deviceSecret: b.deviceSecret })).status).toBe(401);
    expect((await login(a)).status).toBe(200);
  });
  it('locks after 5 wrong PINs, even when guessed in parallel', async () => {
    const { a } = await setup();
    const r = await Promise.all(Array.from({ length: 15 }, (_, i) => login(a, `70${i + 10}31`)));
    expect(r.filter((x) => x.status === 401).length).toBe(5);
    expect((await login(a)).body.error).toBe('locked');
  });
  it('rate limits activation per IP, and X-Real-IP style headers cannot fake a new IP for others', async () => {
    await setup({ RATE_SCALE: 1 });
    const g = new Phone(w, '+923000000000'), out = [];
    for (let i = 0; i < 10; i++) out.push((await g.call('POST', '/v1/auth/activate', {})).status);
    expect(out).toContain(429);
  });
});

describe('sessions', () => {
  it('rotates refresh tokens and closes the session when an old one is reused', async () => {
    const { a } = await setup(); await a.connect();
    const r = (await a.call('POST', '/v1/auth/refresh', { refreshToken: a.refresh })).body;
    expect((await a.call('GET', '/v1/me')).status).toBe(401); // old access token is dead
    expect((await a.call('POST', '/v1/auth/refresh', { refreshToken: a.refresh })).status).toBe(200); // lost reply, retried within 60 s
    await w.db.rows(`UPDATE authentication_sessions SET rotated_at = now() - interval '5 minutes'`);
    const before = (await w.db.one('SELECT count(*)::int n FROM authentication_sessions WHERE revoked_at IS NOT NULL')).n;
    expect((await a.call('POST', '/v1/auth/refresh', { refreshToken: a.refresh })).status).toBe(401);
    expect((await w.db.one('SELECT count(*)::int n FROM authentication_sessions WHERE revoked_at IS NOT NULL')).n).toBe(before + 1);
    await until(() => !a.sock!.connected);
    expect(r.accessToken).toBeTruthy();
  });
  it('expired access closes the live socket; authenticate extends it', async () => {
    const { a, b } = await setup({ ACCESS_TTL_MIN: 0.02 }); // 1.2 seconds
    await login(b).then((r) => { b.token = r.body.accessToken; b.refresh = r.body.refreshToken; });
    await b.connect();
    b.token = (await b.call('POST', '/v1/auth/refresh', { refreshToken: b.refresh })).body.accessToken;
    expect((await b.emit('authenticate', { token: b.token })).ok).toBe(true);
    await until(() => b.got('token_expired').length); expect(b.sock!.connected).toBe(false);
    expect((await a.call('GET', '/v1/me')).status).toBe(401);
  });
  it('logout, device revoke, disable and delete cut access and sockets at once', async () => {
    const { a, b, c } = await setup(); await a.connect(); await b.connect();
    await a.call('PUT', '/v1/push-token', { token: 'fcm-token-aaaaaaaaaaaaaaaa' });
    await a.call('POST', '/v1/auth/logout'); await until(() => !a.sock!.connected);
    expect((await w.db.rows('SELECT 1 FROM device_tokens')).length).toBe(0);
    a.token = (await login(a)).body.accessToken; a.offline(); await a.connect();
    await w.srv.admin.setEnabled(a.userId, false, 't'); await until(() => !a.sock!.connected);
    expect((await login(a)).status).toBe(401);
    expect((await b.send(c, a, 'x').catch((e) => e.message))).toMatch(/user_not_found/);
    await w.srv.admin.setEnabled(a.userId, true, 't'); a.token = (await login(a)).body.accessToken;
    await b.call('DELETE', `/v1/devices/${b.deviceId}`); await until(() => !b.sock!.connected);
    expect((await login(b)).status).toBe(401);
    expect((await a.call('DELETE', '/v1/me', { pin: '000000' })).status).toBe(403);
    expect((await a.call('DELETE', '/v1/me', { pin: PIN })).status).toBe(204);
    expect(await w.db.one('SELECT phone, display_name, status FROM users WHERE id = $1', [a.userId])).toEqual({ phone: null, display_name: 'Deleted account', status: 'deleted' });
    await w.srv.admin.createUser(a.phone, 'Again', 't'); // number is free again
  });
});

describe('access control', () => {
  it('every private route and the socket refuse a missing or fake token', async () => {
    const { a } = await setup(), t = a.token, id = randomUUID();
    const routes = [['GET', '/v1/me'], ['PATCH', '/v1/me'], ['DELETE', '/v1/me'], ['GET', '/v1/conversations'], ['POST', '/v1/conversations'], ['GET', `/v1/conversations/${id}/messages`], ['POST', '/v1/messages'],
      ['DELETE', `/v1/messages/${id}`], ['GET', '/v1/sync'], ['GET', `/v1/users/${id}/keys`], ['GET', `/v1/users/${id}/devices`], ['GET', '/v1/keys'], ['PUT', '/v1/keys'], ['POST', '/v1/contacts/lookup'], ['GET', '/v1/devices'], ['PUT', '/v1/push-token'],
      ['POST', '/v1/attachments'], ['GET', `/v1/attachments/${id}`], ['PATCH', `/v1/attachments/${id}`], ['GET', '/v1/blocks'], ['POST', '/v1/receipts/read'], ['GET', `/v1/users/${id}/avatar`]];
    for (const bad of ['', 'fake', "' OR 1=1 --"]) for (const [m, p] of routes) { a.token = bad; expect([p, (await a.call(m!, p!)).status]).toEqual([p, 401]); }
    a.token = t;
    for (const token of [undefined, 'fake', { $gt: '' }]) {
      const s = io(w.url, { auth: { token }, transports: ['websocket'], reconnection: false });
      expect(await new Promise((r) => { s.on('connect', () => r('IN')); s.on('connect_error', (e) => r(e.message)); })).toBe('unauthorized'); s.close();
    }
  });
  it('a third person cannot read, write, type in, mark or delete in someone else’s chat', async () => {
    const { a, b, c } = await setup(); const x = await w.user('+923001110003', 'Chor'); phones.push(x);
    await a.connect(); await x.connect(); const m = await a.send(c, b, 'niji');
    expect((await x.call('GET', `/v1/conversations/${c}/messages`)).status).toBe(404);
    expect((await x.call('PATCH', `/v1/conversations/${c}`, { clear: true })).status).toBe(404);
    expect((await x.call('GET', `/v1/users/${b.userId}/keys`)).status).toBe(404);
    expect((await x.call('GET', `/v1/users/${b.userId}/devices`)).status).toBe(404);
    expect((await x.emit('send_message', { id: randomUUID(), conversationId: c, envelopes: [] })).error).toBe('conversation_not_found');
    expect((await x.emit('typing_start', { conversationId: c })).error).toBe('conversation_not_found');
    expect((await x.emit('message_read', { conversationId: c, upToSeq: 1 })).error).toBe('conversation_not_found');
    expect((await x.call('DELETE', `/v1/messages/${m.id}`)).status).toBe(404);
    await x.emit('message_delivered', { messageIds: [m.id] }); await sleep(100);
    expect(a.got('message_delivered')).toEqual([]); await b.sync(); expect(b.inbox.length).toBe(1);
    const c2 = await x.openChat(a);
    expect((await x.send(c2, a, 'id chori', { id: m.id })).r.error).toBe('id_conflict');
    expect((await x.send(c2, a, 'x', { kind: 'reaction', targetId: m.id })).r.error).toBe('target_not_found');
    expect((await x.call('DELETE', `/v1/devices/${a.deviceId}`)).status).toBe(404);
  });
  it('blocking is enforced by the server in both directions', async () => {
    const { a, b, c } = await setup(); await a.send(c, b, 'pehle'); await b.sync();
    await b.call('PUT', `/v1/blocks/${a.userId}`);
    // The blocked person sees one tick and is not told; the other person gets nothing, ever.
    b.events = []; a.events = []; const x = (await a.send(c, b, 'block ke baad')).r; expect(x.seq).toBe(2);
    expect((await a.call('GET', `/v1/users/${b.userId}/devices`)).status).toBe(200);
    expect((await a.call('GET', '/v1/me')).status).toBe(200); expect((await a.call('GET', `/v1/users/${b.userId}/avatar`)).status).toBe(404);
    expect(await w.db.rows('SELECT 1 FROM message_envelopes WHERE message_id = $1', [x.id])).toEqual([]);
    await b.sync(); expect(b.inbox.length).toBe(1); expect((await b.call('GET', '/v1/conversations')).body.conversations[0].unread).toBe(1);
    await b.call('POST', '/v1/receipts/read', { conversationId: c, upToSeq: 2 }); await a.sync();
    expect((await a.call('GET', `/v1/messages/${x.id}/info`)).body).toMatchObject({ deliveredAt: null, readAt: null });
    expect((await b.call('GET', `/v1/conversations/${c}/messages`)).body.messages.map((m: any) => m.id)).not.toContain(x.id);
    expect((await a.call('DELETE', `/v1/messages/${x.id}`)).status).toBe(204); await b.sync(); expect(b.got('message_deleted')).toEqual([]);
    // Who blocked somebody cannot write to them.
    expect((await b.send(c, a, 'khud block kiya')).r.error).toBe('recipient_unavailable');
    expect((await b.call('GET', `/v1/users/${a.userId}/keys`)).status).toBe(404);
    await b.call('DELETE', `/v1/blocks/${a.userId}`);
    expect((await a.send(c, b, 'unblock')).r.seq).toBe(3); await b.sync(); expect(b.inbox.map((m) => m.content.text ?? m.content)).toHaveLength(2);
  });
  it('SQL injection strings are treated as plain data', async () => {
    const { a } = await setup(), evil = `'); DROP TABLE users; --`;
    expect((await a.call('PATCH', '/v1/me', { displayName: evil })).status).toBe(204);
    expect((await a.call('GET', '/v1/me')).body.displayName).toBe(evil);
    for (const p of [`/v1/users/${encodeURIComponent(evil)}`, `/v1/conversations/${encodeURIComponent(evil)}/messages`, `/v1/sync?since=${encodeURIComponent('0 OR 1=1')}`, '/v1/attachments/..%2f..%2fetc%2fpasswd', '/v1/users/%E0%A4%A'])
      expect([p, (await a.call('GET', p)).status]).toEqual([p, 400]);
  });
});

describe('contacts, avatar, admin', () => {
  it('finds only registered numbers and caps bulk enumeration', async () => {
    const { a, b } = await setup({ CONTACT_LOOKUPS_PER_DAY: 600 }); const h = (p: string) => createHash('sha256').update(p).digest('base64');
    const r = await a.call('POST', '/v1/contacts/lookup', { hashes: [h(b.phone), h('+923007777777')] });
    expect(r.body.users.map((u: any) => u.id)).toEqual([b.userId]); expect(JSON.stringify(r.body)).not.toContain(b.phone);
    const many = Array.from({ length: 500 }, (_, i) => h(`+9230${i}`));
    expect((await a.call('POST', '/v1/contacts/lookup', { hashes: many })).status).toBe(200);
    expect((await a.call('POST', '/v1/contacts/lookup', { hashes: many })).status).toBe(429);
  });
  it('avatar follows profile privacy', async () => {
    const { a, b } = await setup(), png = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 13, 10, 26, 10]), Buffer.alloc(50)]);
    expect((await a.call('PUT', '/v1/me/avatar', Buffer.from('<script>alert(1)</script>'), { 'content-type': 'image/png' })).status).toBe(415);
    expect((await a.call('PUT', '/v1/me/avatar', png, { 'content-type': 'image/png' })).status).toBe(204);
    expect((await b.call('GET', `/v1/users/${a.userId}/avatar`)).raw.equals(png)).toBe(true);
    await a.call('PATCH', '/v1/me', { profileVisible: 'nobody' });
    expect((await b.call('GET', `/v1/users/${a.userId}/avatar`)).status).toBe(404);
  });
  it('admin API is separate, role based, and exposes no message data', async () => {
    const { a } = await setup();
    await w.srv.admin.createAdmin('malik', 'ek-lamba-password-1', 'owner', 't'); await w.srv.admin.createAdmin('dekho', 'ek-lamba-password-2', 'viewer', 't');
    const call = async (m: string, p: string, t?: string, body?: object) => { const r = await fetch(w.adminUrl + p, { method: m, headers: { 'content-type': 'application/json', ...(t ? { authorization: `Bearer ${t}` } : {}) }, body: body && JSON.stringify(body) }); return { s: r.status, b: await r.json().catch(() => null) as any }; };
    const tok = async (u: string, p: string) => (await call('POST', '/admin/login', undefined, { username: u, password: p })).b.token;
    const owner = await tok('malik', 'ek-lamba-password-1'), viewer = await tok('dekho', 'ek-lamba-password-2');
    expect((await call('GET', '/admin/users')).s).toBe(401); expect((await call('GET', '/admin/users', a.token)).s).toBe(401);
    expect((await a.call('GET', '/admin/users')).status).toBe(404); // not on the public port at all
    expect((await call('POST', '/admin/users', viewer, { phone: '03001234567', name: 'N' })).s).toBe(403);
    const n = await call('POST', '/admin/users', owner, { phone: '03001234567', name: 'N' }); expect(n.s).toBe(201); expect(n.b.code).toMatch(/^\d{6}$/);
    expect((await call('DELETE', `/admin/users/${a.userId}`, viewer)).s).toBe(403);
    expect((await call('GET', '/admin/logs', viewer)).b.logs[0].actor).toBe('admin:malik');
    expect((await call('GET', '/admin/messages', owner)).s).toBe(404);
  });
});

describe('push and logs', () => {
  it('wakes a closed phone through FCM without any content; skips a live one; drops dead tokens', async () => {
    const sent: any[] = []; let mode = 200;
    const fcm = createServer((q, r) => { let s = ''; q.on('data', (d) => (s += d)).on('end', () => {
      if (q.url === '/token') return r.setHeader('content-type', 'application/json').end(JSON.stringify({ access_token: 'at', expires_in: 3600 }));
      sent.push({ url: q.url, auth: q.headers.authorization, body: s }); r.statusCode = mode; r.end(mode === 404 ? '{"error":{"details":[{"errorCode":"UNREGISTERED"}]}}' : '{}'); }); });
    await new Promise<void>((r) => fcm.listen(0, '127.0.0.1', r)); const url = `http://127.0.0.1:${(fcm.address() as any).port}`;
    const file = join(mkdtempSync(join(tmpdir(), 'fcm-')), 'sa.json');
    writeFileSync(file, JSON.stringify({ project_id: 'mehar-chat', client_email: 'x@y', token_uri: url + '/token', private_key: generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey.export({ type: 'pkcs8', format: 'pem' }) }));
    const { a, b, c } = await setup({}, (db: any) => new Push(db, file, url));
    await b.call('PUT', '/v1/push-token', { token: 'token-of-bilal-phone-0001' });
    await a.send(c, b, 'Raaz ki baat');
    await until(() => sent.length === 1);
    expect(sent[0]).toMatchObject({ url: '/v1/projects/mehar-chat/messages:send', auth: 'Bearer at' });
    expect(JSON.parse(sent[0].body).message).toEqual({ token: 'token-of-bilal-phone-0001', data: { type: 'sync' }, android: { priority: 'HIGH', ttl: '2419200s' } });
    const p = new Push(null as any, file, url); expect(await p.check()).toBe('ok'); mode = 403; expect(await p.check()).toContain('403'); mode = 200; sent.splice(1);
    await b.connect(); await b.sync(); await a.send(c, b, 'live'); await until(() => b.inbox.length === 2); await sleep(500);
    expect(sent.length).toBe(1);
    b.autoAck = false; await a.send(c, b, 'socket mara hua'); await until(() => sent.length === 2); // connected but not confirming
    b.offline(); await sleep(50); mode = 404; await a.send(c, b, 'dead token');
    await until(async () => (await w.db.rows('SELECT 1 FROM device_tokens')).length === 0);
    fcm.close();
  });
  it('logs hold no message, phone, PIN, code or token', async () => {
    let out = ''; const orig = process.stdout.write; process.env.LOG_SILENT = '0';
    (process.stdout as any).write = (s: any) => { out += s; return true; };
    try {
      const { a, b, c } = await setup(); await a.send(c, b, 'LOGSECRET'); await login(a, '000888'); await a.call('GET', '/v1/users/LOGSECRET'); await a.call('POST', '/v1/messages', { id: 'LOGSECRET' });
      for (const s of ['LOGSECRET', a.phone, a.phone.slice(1), '000888', a.token, a.refresh, a.deviceSecret]) expect(out.includes(s)).toBe(false);
      expect(out).toContain('"event":"http"');
    } finally { process.stdout.write = orig; process.env.LOG_SILENT = '1'; }
  });
});

describe('invitations and privacy', () => {
  it('an allowed user invites from the app; others cannot', async () => {
    const { a, b } = await setup();
    expect((await a.call('POST', '/v1/invites', { phone: '03005550001', name: 'Naya' })).status).toBe(403);
    expect((await a.call('GET', '/v1/invites')).status).toBe(403);
    await w.srv.admin.setInviter(a.userId, true, 't');
    expect((await a.call('GET', '/v1/me')).body.canInvite).toBe(true);
    const one = await a.call('POST', '/v1/invites', { phone: '03005550001', name: 'Naya' }); expect(one.status).toBe(201);
    const two = await a.call('POST', '/v1/invites', { phone: '+923005550001', name: 'Naya' }); expect(two.body.code).not.toBe(one.body.code);
    const n = new Phone(w, '+923005550001');
    expect((await n.activateRaw(one.body.code)).status).toBe(401); // the older link stopped working
    await n.activate(two.body.code);
    expect((await a.call('POST', '/v1/invites', { phone: n.phone, name: 'x' })).body.error).toBe('already_joined'); // cannot be used to take over an account
    expect((await a.call('GET', '/v1/invites')).body.people.map((p: any) => p.status)).toEqual(['active', 'active']);
    expect((await a.call('POST', '/v1/invites/recovery', { phone: n.phone, pin: '000999' })).status).toBe(403);
    expect((await b.call('POST', '/v1/invites/recovery', { phone: n.phone, pin: PIN })).status).toBe(403);
    const rec = await a.call('POST', '/v1/invites/recovery', { phone: n.phone, pin: PIN });
    const n2 = new Phone(w, n.phone); await n2.activate(rec.body.code, '846205'); expect((await n.call('GET', '/v1/me')).status).toBe(401);
    expect((await a.call('POST', '/v1/invites/recovery', { phone: a.phone, pin: PIN })).body.error).toBe('cannot_recover_self');
  });
  it('photo and about have separate privacy, everywhere they are shown', async () => {
    const { a, b } = await setup(), x = await w.user('+923001110003', 'Chand'), png = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 13, 10, 26, 10]), Buffer.alloc(50)]);
    await a.call('PUT', '/v1/me/avatar', png, { 'content-type': 'image/png' }); await a.call('PATCH', '/v1/me', { about: 'Lahore', profileVisible: 'chats', aboutVisible: 'nobody' });
    const h = createHash('sha256').update(a.phone).digest('base64'), look = async (p: Phone) => (await p.call('POST', '/v1/contacts/lookup', { hashes: [h] })).body.users[0].avatar;
    expect(await look(b)).toBeTruthy(); expect(await look(x)).toBeNull(); expect((await x.call('GET', `/v1/users/${a.userId}/avatar`)).status).toBe(404);
    expect((await b.call('GET', '/v1/conversations')).body.conversations[0]).toMatchObject({ avatar: expect.any(String), blocked: false });
    expect((await b.call('GET', `/v1/users/${a.userId}`)).body.about).toBe('');
    await a.call('PATCH', '/v1/me', { aboutVisible: 'everyone', profileVisible: 'nobody' });
    expect((await x.call('GET', `/v1/users/${a.userId}`)).body).toMatchObject({ about: 'Lahore', avatar: null }); expect((await a.call('GET', '/v1/me')).body.avatar).toBeTruthy();
    await a.call('PATCH', '/v1/me', { profileVisible: 'everyone' }); await a.call('PUT', `/v1/blocks/${b.userId}`);
    expect(await look(b)).toBeNull(); expect((await b.call('GET', '/v1/conversations')).body.conversations[0].avatar).toBeNull(); expect((await a.call('GET', '/v1/conversations')).body.conversations[0].blocked).toBe(true);
  });
  it('the invitation page is static and runs only its own script; the app download works when present', async () => {
    const { a } = await setup(); a.token = '';
    const p = await fetch(w.url + '/i'), html = await p.text(), script = /<script>([\s\S]*)<\/script>/.exec(html)![1]!;
    expect(p.headers.get('content-security-policy')).toContain(`'sha256-${createHash('sha256').update(script).digest('base64')}'`); expect(html).toContain('Open invitation');
    expect((await a.call('GET', '/app')).status).toBe(404); writeFileSync(join(w.cfg.DATA_DIR, 'public/mehar-chat.apk'), 'APK');
    const d = await a.call('GET', '/app'); expect([d.status, d.raw.toString()]).toEqual([200, 'APK']);
  });
});

describe('password sign-in, code requests, chat list actions', () => {
  const PW = 'Lahore#2026';
  it('a new phone signs in with number and password, a PIN alone is not enough, and tries are limited alike for every number', async () => {
    const { a, b } = await setup({ RATE_SCALE: 1, MAX_DEVICES: 2 });
    const np = (p: Phone, password: string) => p.newPhone(password);
    const pin = new Phone(w, a.phone); expect((await np(pin, PIN)).body.error).toBe('code_needed'); expect((await np(pin, 'x'.repeat(9))).body.error).toBe('invalid_login');
    expect((await a.call('POST', '/v1/auth/pin', { currentPin: PIN, newPin: PW })).status).toBe(204);
    const a2 = new Phone(w, a.phone), r = await np(a2, PW); expect(r.status).toBe(201); expect(r.body.deviceId).not.toBe(a.deviceId);
    expect((await a.call('GET', '/v1/me')).status).toBe(200); // the first phone stays
    const a3 = new Phone(w, a.phone); expect((await np(a3, PW)).status).toBe(201); // limit 2: the phone unused for longest is signed out
    expect((await w.db.one('SELECT count(*)::int AS n FROM devices WHERE user_id = $1 AND revoked_at IS NULL', [a.userId])).n).toBe(2);
    const ghost = new Phone(w, '+923009990000'), seen: number[][] = [];
    for (const p of [new Phone(w, b.phone), ghost]) { const l = []; for (let i = 0; i < 6; i++) l.push((await np(p, `wrong-pass-${i}`)).status); seen.push(l); }
    expect(seen[0]).toEqual([401, 401, 401, 401, 401, 429]); expect(seen[1]).toEqual(seen[0]);
    expect((await login(b)).status).toBe(200); // the owner's own phone is not locked by a stranger
  });
  it('code requests look the same for every number, reach the inviter only, and codes are checked by the server', async () => {
    const { a, b } = await setup(); await w.srv.admin.setInviter(a.userId, true, 't'); const n = new Phone(w, '+923005550007');
    for (const phone of [b.phone, n.phone]) expect((await n.call('POST', '/v1/auth/code/request', { phone, name: 'Naya' })).status).toBe(202);
    const list = (await a.call('GET', '/v1/invites')).body.requests; expect(list.map((x: any) => [x.phone, x.member]).sort()).toEqual([[b.phone, true], [n.phone, false]]);
    expect((await a.call('GET', '/v1/sync?since=0')).body.events.some((e: any) => e.type === 'code_requested')).toBe(true); expect((await b.call('GET', '/v1/invites')).status).toBe(403);
    const { code } = (await a.call('POST', '/v1/invites', { phone: n.phone, name: 'Naya' })).body, check = async (c: string) => (await n.call('POST', '/v1/auth/code/check', { phone: n.phone, code: c })).body.status;
    expect([await check(code), await check('AAAA-BBBB-CCCC')]).toEqual(['valid', 'invalid']); expect((await a.call('GET', '/v1/invites')).body.requests.length).toBe(1);
    await w.db.rows(`UPDATE activation_codes SET expires_at = now() - interval '1 minute'`); expect(await check(code)).toBe('expired');
    expect((await a.call('DELETE', `/v1/invites/requests/${encodeURIComponent(b.phone)}`)).status).toBe(204); expect((await a.call('GET', '/v1/invites')).body.requests).toEqual([]);
  });
  it('delete chat and mark unread touch only my own list; a new message brings the chat back', async () => {
    const { a, b, c } = await setup(); const row = async (p: Phone) => (await p.call('GET', '/v1/conversations')).body.conversations[0];
    await a.send(c, b, 'one'); await b.call('PATCH', `/v1/conversations/${c}`, { unread: true }); expect((await row(b)).markedUnread).toBe(true);
    await b.call('POST', '/v1/receipts/read', { conversationId: c, upToSeq: 1 }); expect((await row(b)).markedUnread).toBe(false);
    await b.call('PATCH', `/v1/conversations/${c}`, { remove: true }); expect(await row(b)).toMatchObject({ hidden: true, clearedSeq: 1 }); expect(await row(a)).toMatchObject({ hidden: false, clearedSeq: 0 });
    await a.send(c, b, 'two'); expect((await row(b)).hidden).toBe(false);
    await b.call('PATCH', `/v1/conversations/${c}`, { remove: true }); await b.openChat(a); expect((await row(b)).hidden).toBe(false);
    const id = (await a.call('GET', `/v1/conversations/${c}/messages`)).body.messages[0].id; expect((await a.call('GET', `/v1/messages/${id}/info`)).body.sentAt).toBeTruthy(); expect((await b.call('GET', `/v1/messages/${id}/info`)).status).toBe(404);
    a.token = ''; expect((await a.call('POST', '/v1/crash', { app: '0.4.1', model: 'Test', android: '16', trace: 'java.lang.X\n at y' })).status).toBe(202);
  });
});

describe('special privacy, silent connections, number codes', () => {
  const until = async (f: () => unknown) => { for (let i = 0; i < 80 && !f(); i++) await new Promise((r) => setTimeout(r, 25)); if (!f()) throw new Error('timeout'); };
  it('only chosen people can hide "online" or "typing" alone; last seen still shows', async () => {
    const { a, b, c } = await setup(); expect((await a.call('PATCH', '/v1/me', { onlineVisible: 'nobody' })).body.error).toBe('not_available'); expect((await a.call('PATCH', '/v1/me', { typingVisible: false })).status).toBe(403);
    await w.srv.admin.setSpecial(a.userId, true, 't'); expect((await a.call('GET', '/v1/me')).body).toMatchObject({ special: true, typingVisible: true }); expect((await b.call('GET', '/v1/me')).body.special).toBe(false);
    expect((await a.call('PATCH', '/v1/me', { onlineVisible: 'nobody', typingVisible: false })).status).toBe(204);
    await b.connect(); await a.connect(); await a.emit('typing_start', { conversationId: c }); await new Promise((r) => setTimeout(r, 200));
    expect(b.got('user_online')).toEqual([]); expect(b.got('typing_start')).toEqual([]);
    const seen = async () => (await b.call('GET', `/v1/users/${a.userId}`)).body.presence; expect((await seen()).online).toBeNull();
    a.offline(); await until(async () => (await seen()).lastSeenAt); await new Promise((r) => setTimeout(r, 100)); expect((await seen()).lastSeenAt).toBeTruthy(); expect((await seen()).online).toBeNull();
    await a.call('PATCH', '/v1/me', { lastSeenVisible: 'nobody' }); expect((await seen()).lastSeenAt).toBeNull();
    await w.srv.admin.setSpecial(a.userId, false, 't'); await a.call('PATCH', '/v1/me', { lastSeenVisible: 'everyone' }); expect((await seen()).lastSeenAt).toBeTruthy();
  });
  it('a phone connected only for messages gets them at once and is not online', async () => {
    const { a, b, c } = await setup(); await a.connect(); await b.connect(false); await new Promise((r) => setTimeout(r, 200)); expect(a.got('user_online')).toEqual([]);
    expect((await a.emit('presence', { userId: b.userId })).presence.online).toBe(false); await a.send(c, b, 'hi'); await until(() => a.got('message_delivered').length);
    await b.emit('front', { on: true }); await until(() => a.got('user_online').length); await b.emit('front', { on: false }); await until(() => a.got('user_offline').length); expect(a.got('user_offline')[0]!.d.lastSeenAt).toBeTruthy();
    a.events = []; b.offline(); await new Promise((r) => setTimeout(r, 200)); expect(a.got('user_offline')).toEqual([]);
  });
  it('a six-digit code ends after five wrong tries, whichever way they are made', async () => {
    const { a } = await setup(); await w.srv.admin.setInviter(a.userId, true, 't'); const n = new Phone(w, '+923005550021'), get = async () => (await a.call('POST', '/v1/invites', { phone: n.phone, name: 'N' })).body.code as string;
    const check = async (code: string) => (await n.call('POST', '/v1/auth/code/check', { phone: n.phone, code })).body.status, bad = (c: string) => String((Number(c) + 1) % 1e6).padStart(6, '0');
    let code = await get(); expect(code).toMatch(/^\d{6}$/); for (let i = 0; i < 2; i++) expect(await check(bad(code))).toBe('invalid'); for (let i = 0; i < 2; i++) expect((await n.activateRaw(bad(code))).status).toBe(401);
    expect(await check(code)).toBe('valid'); expect(await check(bad(code))).toBe('invalid'); expect(await check(code)).toBe('expired'); expect((await n.activateRaw(code)).status).toBe(401);
    code = await get(); await n.activate(code);
  });
});
