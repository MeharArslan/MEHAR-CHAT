import { randomUUID } from 'node:crypto';
import { createHash } from 'node:crypto';
import { rename, writeFile } from 'node:fs/promises';
import express, { type NextFunction, type Request, type Response } from 'express';
import { z } from 'zod';
import type { Admin, Role } from './admin.js';
import { activateSchema, newPhoneSchema, firebaseSchema, announceDevices, audit, b64, loginSchema, keysSchema, storeKeys, type Auth, type Principal } from './auth.js';
import type { Config } from './config.js';
import type { Db } from './db.js';
import type { Files } from './files.js';
import { idsSchema, MAY_SEE, readSchema, sendSchema, type Messages } from './messages.js';
import type { Realtime } from './realtime.js';
import { normalizePhone, ApiError, log, type RateLimiter } from './util.js';

export type Deps = { db: Db; cfg: Config; auth: Auth; messages: Messages; files: Files; admin: Admin; limits: RateLimiter; rt: () => Realtime };

const parse = <T>(s: z.ZodType<T>, v: unknown): T => {
  const r = s.safeParse(v);
  if (!r.success) throw new ApiError(400, 'bad_request', { fields: r.error.issues.map((i) => i.path.join('.')) }); // names only, never values
  return r.data;
};
const uuid = (v: unknown) => parse(z.uuid(), v);
const bearer = (q: Request) => /^Bearer (\S+)$/.exec(q.headers.authorization ?? '')?.[1];

function base() {
  const app = express();
  app.disable('x-powered-by');
  app.set('trust proxy', 'loopback');
  app.use((q, r, next) => {
    const t = Date.now();
    r.setHeader('Cache-Control', 'no-store');
    r.setHeader('X-Content-Type-Options', 'nosniff');
    r.on('finish', () => log('info', 'http', { m: q.method, route: q.route?.path ?? 'unmatched', s: r.statusCode, ms: Date.now() - t }));
    next();
  });
  return app;
}
function finish(app: express.Express) {
  app.use((_q, _r, next) => next(new ApiError(404, 'not_found')));
  app.use((e: any, q: Request, r: Response, _n: NextFunction) => {
    if (r.headersSent) return void r.destroy();
    if (e instanceof ApiError) return void r.status(e.status).json({ error: e.code, ...e.extra });
    if (e?.type === 'entity.too.large') return void r.status(413).json({ error: 'too_large' });
    if (e?.type === 'entity.parse.failed' || e instanceof URIError) return void r.status(400).json({ error: 'bad_request' });
    if (e?.code === 'ENOENT') return void r.status(404).json({ error: 'not_found' });
    log('error', 'http_failed', { route: q.route?.path, reason: e?.name, code: e?.code });
    r.status(500).json({ error: 'server_error' });
  });
  return app;
}

const INVITE_SCRIPT = `var p=new URLSearchParams(location.hash.slice(1)),n=p.get('p')||'',c=p.get('c')||'',a=document.getElementById('open');
if(/^[0-9]{8,15}$/.test(n)&&/^[0-9]{6}$/.test(c)){a.href='meharchat://activate?p='+n+'&c='+c}else{a.remove();document.getElementById('bad').hidden=false}`;
const INVITE_SCRIPT_HASH = 'sha256-' + createHash('sha256').update(INVITE_SCRIPT).digest('base64');
const INVITE_PAGE = `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex"><title>MEHAR CHAT invitation</title>
<style>:root{color-scheme:light dark}body{font:17px/1.5 system-ui,sans-serif;margin:0;min-height:100vh;display:grid;place-items:center;background:light-dark(#f1f5f2,#0f1714);color:light-dark(#14201b,#e4ebe7)}
main{max-width:22rem;padding:2rem}h1{font-size:1.5rem;margin:0 0 .5rem}a{display:block;text-align:center;padding:.9rem;border-radius:1.6rem;margin:.75rem 0;text-decoration:none;font-weight:600}
#open{background:#0b7a5b;color:#fff}#get{border:1px solid #0b7a5b;color:light-dark(#0b7a5b,#5fd3a8)}p{margin:.5rem 0}</style>
<main><h1>You are invited to MEHAR CHAT</h1><p>Private one-to-one messages.</p><p>1. Install the app. If you already have it, skip this.</p><a id="get" href="/app">Install the app</a>
<p>2. Come back to this page and open your invitation.</p><a id="open" href="#">Open invitation</a><p id="bad" hidden>This link is not complete. Ask for a new one.</p></main><script>${INVITE_SCRIPT}</script></html>`;

export function publicApp({ db, cfg, auth, messages, files, admin, limits, rt }: Deps) {
  const app = base();
  const json = express.json({ limit: '1mb' });
  const ip = (q: Request) => q.ip ?? 'unknown';
  const MIN = 60_000, HOUR = 60 * MIN;

  app.get('/health', async (_q, r) => { await db.one('SELECT 1'); r.json({ ok: true }); });

  // What an invitation link opens. The number and code are after the #, which browsers never send to a server.
  app.get('/i', (_q, r) => {
    r.setHeader('Content-Security-Policy', `default-src 'none'; style-src 'unsafe-inline'; script-src '${INVITE_SCRIPT_HASH}'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`);
    r.setHeader('Referrer-Policy', 'no-referrer');
    r.type('html').send(INVITE_PAGE);
  });
  app.get('/app', (q, r) => {
    limits.take(`apk:${ip(q)}`, 20, HOUR);
    r.type('application/vnd.android.package-archive').attachment('mehar-chat.apk').sendFile(files.path('public/mehar-chat.apk'), { cacheControl: false });
  });

  app.post('/v1/auth/activate', json, async (q, r) => {
    limits.take(`act:${ip(q)}`, 10, 15 * MIN);
    r.status(201).json(await auth.activate(parse(activateSchema, q.body)));
  });
  /** Firebase (Google / email+password) login: verifies the Firebase token, then registers the device like phone login. */
  app.post('/v1/auth/firebase', json, async (q, r) => {
    limits.take(`fb:${ip(q)}`, 20, 15 * MIN);
    r.status(201).json(await auth.firebaseActivate(parse(firebaseSchema, q.body)));
  });
  /** Number and password on a new phone. Counted per number before anything is looked up, so every number answers alike. */
  app.post('/v1/auth/login/new-phone', json, async (q, r) => {
    limits.take(`login:${ip(q)}`, 20, 15 * MIN);
    const b = parse(newPhoneSchema, q.body), phone = normalizePhone(b.phone);
    limits.take(`pw:${phone}`, 5, 15 * MIN); limits.take(`pwday:${phone}`, 20, 24 * HOUR);
    r.status(201).json(await auth.loginNewPhone(b));
  });
  app.post('/v1/auth/code/request', json, async (q, r) => {
    limits.take(`code:${ip(q)}`, 10, HOUR);
    const b = parse(z.object({ phone: z.string().max(24), name: z.string().trim().max(60).default('') }), q.body);
    limits.take(`code:${normalizePhone(b.phone)}`, 3, HOUR);
    await auth.requestCode(b.phone, b.name);
    r.status(202).json({});
  });
  app.post('/v1/auth/code/check', json, async (q, r) => {
    limits.take(`act:${ip(q)}`, 10, 15 * MIN);
    const b = parse(z.object({ phone: z.string().max(24), code: z.string().max(32) }), q.body);
    r.json(await auth.checkCode(b.phone, b.code));
  });
  /** Sent only after the person agrees. Open, because the app may crash before anyone can sign in. */
  app.post('/v1/crash', express.json({ limit: '24kb' }), async (q, r) => {
    limits.take(`crash:${ip(q)}`, 10, HOUR);
    const b = parse(z.object({ app: z.string().max(40), model: z.string().max(80), android: z.string().max(40), trace: z.string().min(1).max(16_000) }), q.body);
    await db.rows('INSERT INTO crash_reports (app, phone_model, android, trace) VALUES ($1,$2,$3,$4)', [b.app, b.model, b.android, b.trace]);
    await db.rows('DELETE FROM crash_reports WHERE id <= (SELECT max(id) FROM crash_reports) - 500');
    r.status(202).json({});
  });

  app.post('/v1/auth/login', json, async (q, r) => {
    limits.take(`login:${ip(q)}`, 20, 15 * MIN);
    r.json(await auth.login(parse(loginSchema, q.body)));
  });
  app.post('/v1/auth/refresh', json, async (q, r) => {
    limits.take(`refresh:${ip(q)}`, 120, 15 * MIN);
    r.json(await auth.refresh(parse(z.object({ refreshToken: z.string().max(200) }), q.body).refreshToken));
  });

  // Everything below needs a valid session.
  const me = (r: Response) => r.locals.p as Principal;
  app.use('/v1', async (q, r, next) => {
    limits.take(`ip:${ip(q)}`, 1200, MIN);
    const p = (r.locals.p = await auth.authenticate(bearer(q)));
    limits.take(`user:${p.userId}`, 600, MIN);
    next();
  });
  app.post('/v1/auth/logout', async (_q, r) => { await auth.logout(me(r)); r.sendStatus(204); });
  app.post('/v1/auth/pin', json, async (q, r) => {
    limits.take(`pin:${me(r).userId}`, 5, 15 * MIN);
    const b = parse(z.object({ currentPin: z.string().max(64), newPin: z.string().max(64) }), q.body);
    await auth.changePin(me(r), b.currentPin, b.newPin);
    r.sendStatus(204);
  });

  // --- profile and settings
  app.get('/v1/me', async (_q, r) => {
    r.json(await db.one(
      `SELECT u.id, u.phone, u.display_name AS "displayName", u.about, u.avatar_file AS avatar, u.can_invite AS "canInvite", u.special_privacy AS "special", s.typing_visible AS "typingVisible", s.about_visible AS "aboutVisible", s.last_seen_visible AS "lastSeenVisible",
         s.online_visible AS "onlineVisible", s.profile_visible AS "profileVisible", s.read_receipts AS "readReceipts"
       FROM users u JOIN user_settings s ON s.user_id = u.id WHERE u.id = $1`, [me(r).userId]));
  });
  const who = z.enum(['everyone', 'chats', 'nobody']);
  app.patch('/v1/me', json, async (q, r) => {
    const b = parse(z.strictObject({
      displayName: z.string().trim().min(1).max(60).optional(), about: z.string().max(140).optional(),
      lastSeenVisible: who.optional(), onlineVisible: who.optional(), profileVisible: who.optional(), aboutVisible: who.optional(), readReceipts: z.boolean().optional(), typingVisible: z.boolean().optional(),
    }), q.body);
    await db.tx(async (t) => {
      // Hiding only "online" or only "typing" is for chosen people. For everyone else "online" goes with "last seen".
      const special = (await t.one('SELECT special_privacy AS on FROM users WHERE id = $1', [me(r).userId]))!.on as boolean;
      if (!special && (b.onlineVisible !== undefined || b.typingVisible !== undefined)) throw new ApiError(403, 'not_available');
      if (!special) b.onlineVisible = b.lastSeenVisible;
      await t.rows('UPDATE users SET display_name = coalesce($2, display_name), about = coalesce($3, about) WHERE id = $1', [me(r).userId, b.displayName ?? null, b.about ?? null]);
      await t.rows(
        `UPDATE user_settings SET last_seen_visible = coalesce($2, last_seen_visible), online_visible = coalesce($3, online_visible),
           profile_visible = coalesce($4, profile_visible), read_receipts = coalesce($5, read_receipts), about_visible = coalesce($6, about_visible), typing_visible = coalesce($7, typing_visible) WHERE user_id = $1`,
        [me(r).userId, b.lastSeenVisible ?? null, b.onlineVisible ?? null, b.profileVisible ?? null, b.readReceipts ?? null, b.aboutVisible ?? null, b.typingVisible ?? null]);
    });
    r.sendStatus(204);
  });
  app.put('/v1/me/avatar', express.raw({ type: ['image/jpeg', 'image/png', 'image/webp'], limit: '1mb' }), async (q, r) => {
    const b = q.body as Buffer;
    const ok = Buffer.isBuffer(b) && b.length > 12 && (b.readUInt16BE(0) === 0xffd8 || b.readUInt32BE(0) === 0x89504e47 || b.toString('latin1', 8, 12) === 'WEBP');
    if (!ok) throw new ApiError(415, 'not_an_image');
    const name = randomUUID();
    await writeFile(files.path(`avatars/${name}.tmp`), b, { mode: 0o600 });
    await rename(files.path(`avatars/${name}.tmp`), files.path(`avatars/${name}`));
    const old = await db.one(
      'UPDATE users u SET avatar_file = $2 FROM (SELECT id, avatar_file FROM users WHERE id = $1 FOR UPDATE) o WHERE u.id = o.id RETURNING o.avatar_file AS old', [me(r).userId, name]);
    if (old?.old) await files.remove([`avatars/${old.old}`]);
    r.sendStatus(204);
  });
  app.delete('/v1/me/avatar', async (_q, r) => {
    const o = await db.one('SELECT avatar_file FROM users WHERE id = $1', [me(r).userId]);
    await db.rows('UPDATE users SET avatar_file = NULL WHERE id = $1', [me(r).userId]);
    if (o?.avatar_file) await files.remove([`avatars/${o.avatar_file}`]);
    r.sendStatus(204);
  });
  app.delete('/v1/me', json, async (q, r) => {
    limits.take(`pin:${me(r).userId}`, 5, 15 * MIN);
    await auth.checkPin(me(r).userId, parse(z.object({ pin: z.string().max(64) }), q.body).pin);
    await files.remove(await auth.deleteAccount(me(r).userId, `user:${me(r).userId}`));
    r.sendStatus(204);
  });

  const profile = async (viewer: string, id: string) => {
    const u = await db.one(
      `SELECT u.display_name AS "displayName", CASE WHEN ${MAY_SEE('s.about_visible', '$2::uuid')} THEN u.about ELSE '' END AS about,
         CASE WHEN ${MAY_SEE('s.profile_visible', '$2::uuid')} THEN u.avatar_file END AS avatar
       FROM users u JOIN user_settings s ON s.user_id = u.id WHERE u.id = $1 AND u.status = 'active'`, [id, viewer]);
    if (!u) throw new ApiError(404, 'user_not_found');
    return u;
  };
  app.get('/v1/users/:id', async (q, r) => {
    const id = uuid(q.params.id);
    r.json({ id, ...(await profile(me(r).userId, id)), presence: await rt().presenceOf(me(r).userId, id) });
  });
  app.get('/v1/users/:id/avatar', async (q, r) => {
    const u = await profile(me(r).userId, uuid(q.params.id));
    if (!u.avatar) throw new ApiError(404, 'no_avatar');
    r.type('application/octet-stream').sendFile(files.path(`avatars/${u.avatar}`), { cacheControl: false });
  });

  // --- inviting people from inside the app. Only for users the admin has allowed (mehar-chat inviter <phone> on).
  const inviter = async (r: Response) => {
    if (!(await db.one('SELECT 1 FROM users WHERE id = $1 AND can_invite', [me(r).userId]))) throw new ApiError(403, 'not_an_inviter');
    return `user:${me(r).userId}`;
  };
  app.get('/v1/invites', async (_q, r) => {
    await inviter(r);
    r.json({ people: await db.rows(`SELECT phone, display_name AS name, status FROM users WHERE status <> 'deleted' AND id <> $1 ORDER BY status DESC, lower(display_name)`, [me(r).userId]),
      requests: await db.rows(`SELECT c.phone, coalesce(u.display_name, c.name) AS name, coalesce(u.status = 'active', false) AS member, c.created_at AS at
        FROM code_requests c LEFT JOIN users u ON u.phone = c.phone WHERE u.status IS DISTINCT FROM 'disabled' AND c.phone <> (SELECT phone FROM users WHERE id = $1) ORDER BY c.created_at DESC LIMIT 100`, [me(r).userId]) });
  });
  app.delete('/v1/invites/requests/:phone', async (q, r) => {
    await inviter(r);
    await db.rows('DELETE FROM code_requests WHERE phone = $1', [normalizePhone(q.params.phone!)]);
    r.sendStatus(204);
  });
  app.post('/v1/invites', json, async (q, r) => {
    const actor = await inviter(r);
    limits.take(`invite:${me(r).userId}`, 60, HOUR);
    const b = parse(z.object({ phone: z.string().max(24), name: z.string().trim().min(1).max(60) }), q.body);
    r.status(201).json(await admin.invite(b.phone, b.name, actor));
  });
  /** New phone or forgotten PIN. It would let the holder into an account, so the inviter's own PIN is needed. */
  app.post('/v1/invites/recovery', json, async (q, r) => {
    const actor = await inviter(r);
    limits.take(`pin:${me(r).userId}`, 5, 15 * MIN);
    const b = parse(z.object({ phone: z.string().max(24), pin: z.string().max(64) }), q.body);
    await auth.checkPin(me(r).userId, b.pin);
    const id = await admin.userIdByPhone(b.phone);
    if (id === me(r).userId) throw new ApiError(400, 'cannot_recover_self');
    r.status(201).json(await admin.issueCode(id, 'recovery', actor));
  });

  // --- contacts: the phone sends sha256(E.164) only. Nothing sent here is stored.
  app.post('/v1/contacts/lookup', json, async (q, r) => {
    const { hashes } = parse(z.object({ hashes: z.array(b64(32, 32)).min(1).max(500) }), q.body);
    const p = me(r);
    const used = await db.one(
      `INSERT INTO contact_lookup_usage (user_id, day, count) VALUES ($1, current_date, $2)
       ON CONFLICT (user_id, day) DO UPDATE SET count = contact_lookup_usage.count + $2 RETURNING count`, [p.userId, hashes.length]);
    if (used.count > cfg.CONTACT_LOOKUPS_PER_DAY) throw new ApiError(429, 'daily_lookup_limit');
    r.json({ users: (await db.rows(
      `SELECT encode(u.phone_hash, 'base64') AS hash, u.id, u.display_name AS "displayName", CASE WHEN ${MAY_SEE('s.profile_visible', '$2::uuid')} THEN u.avatar_file END AS avatar
       FROM users u JOIN user_settings s ON s.user_id = u.id WHERE u.phone_hash = ANY($1::bytea[]) AND u.status = 'active' AND u.id <> $2`, [hashes, p.userId])) });
  });

  // --- blocking
  app.get('/v1/blocks', async (_q, r) => { r.json({ users: await db.rows(
    'SELECT u.id, u.display_name AS "displayName", b.created_at AS "blockedAt" FROM blocked_users b JOIN users u ON u.id = b.blocked_id WHERE b.blocker_id = $1 ORDER BY 3 DESC', [me(r).userId]) }); });
  app.put('/v1/blocks/:id', async (q, r) => {
    const id = uuid(q.params.id);
    if (id === me(r).userId) throw new ApiError(400, 'cannot_block_self');
    const u = await db.one(`INSERT INTO blocked_users (blocker_id, blocked_id) SELECT $1, id FROM users WHERE id = $2 ON CONFLICT (blocker_id, blocked_id) DO UPDATE SET blocked_id = EXCLUDED.blocked_id RETURNING 1`, [me(r).userId, id]);
    if (!u) throw new ApiError(404, 'user_not_found');
    r.sendStatus(204);
  });
  app.delete('/v1/blocks/:id', async (q, r) => { await db.rows('DELETE FROM blocked_users WHERE blocker_id = $1 AND blocked_id = $2', [me(r).userId, uuid(q.params.id)]); r.sendStatus(204); });

  // --- devices, push token, encryption keys
  app.get('/v1/devices', async (_q, r) => { r.json({ devices: await db.rows(
    `SELECT id, name, created_at AS "createdAt", last_active_at AS "lastActiveAt", id = $2 AS current FROM devices WHERE user_id = $1 AND revoked_at IS NULL ORDER BY created_at`, [me(r).userId, me(r).deviceId]) }); });
  app.delete('/v1/devices/:id', async (q, r) => {
    const id = uuid(q.params.id), p = me(r);
    await db.tx(async (t) => {
      if (!(await auth.revokeDevices(t, p.userId, id))) throw new ApiError(404, 'device_not_found');
      await announceDevices(t, p.userId);
      await audit(t, `user:${p.userId}`, 'device.revoked', id);
    });
    r.sendStatus(204);
  });
  app.put('/v1/push-token', json, async (q, r) => {
    const { token } = parse(z.object({ token: z.string().min(20).max(4096) }), q.body);
    await db.tx(async (t) => {
      await t.rows('DELETE FROM device_tokens WHERE token = $1 AND device_id <> $2', [token, me(r).deviceId]); // same phone, other account
      await t.rows('INSERT INTO device_tokens (device_id, token) VALUES ($1,$2) ON CONFLICT (device_id) DO UPDATE SET token = EXCLUDED.token, updated_at = now()', [me(r).deviceId, token]);
    });
    r.sendStatus(204);
  });
  app.delete('/v1/push-token', async (_q, r) => { await db.rows('DELETE FROM device_tokens WHERE device_id = $1', [me(r).deviceId]); r.sendStatus(204); });
  app.get('/v1/keys', async (_q, r) => {
    const rows = await db.rows('SELECT one_time, slot, count(*)::int AS n, min(key_id) AS "keyId", max(created_at) AS at FROM encryption_pre_keys WHERE device_id = $1 GROUP BY 1, 2', [me(r).deviceId]);
    r.json({ oneTime: Object.fromEntries(rows.filter((x) => x.one_time).map((x) => [x.slot, x.n])),
      reusable: rows.filter((x) => !x.one_time).map((x) => ({ slot: x.slot, keyId: x.keyId, createdAt: x.at })) });
  });
  app.put('/v1/keys', json, async (q, r) => {
    const k = parse(keysSchema, q.body);
    await db.tx((t) => storeKeys(t, me(r).deviceId, k));
    r.sendStatus(204);
  });
  const flat = (s: string) => s.replace(/\n/g, '');
  const partner = async (p: Principal, id: string) => {
    if (id === p.userId) return;
    const ok = await db.one(`SELECT 1 FROM conversations c JOIN users u ON u.id = $1 AND u.status = 'active'
      WHERE c.user_a = least($1::uuid,$2::uuid) AND c.user_b = greatest($1::uuid,$2::uuid) AND NOT EXISTS (SELECT 1 FROM blocked_users b WHERE b.blocker_id = $2 AND b.blocked_id = $1)`, [id, p.userId]); // who was blocked is not told
    if (!ok) throw new ApiError(404, 'user_not_found');
  };
  const deviceRows = (q: Pick<Db, 'rows'>, id: string, p: Principal, only: string | null) => q.rows(
    `SELECT d.id AS "deviceId", d.device_number AS "deviceNumber", d.suite, encode(i.data, 'base64') AS identity
     FROM devices d JOIN encryption_identity_keys i ON i.device_id = d.id
     WHERE d.user_id = $1 AND d.revoked_at IS NULL AND d.id <> $2 AND ($3::uuid IS NULL OR d.id = $3) ORDER BY d.device_number`, [id, p.deviceId, only]);
  /** Who to encrypt for, and their identity keys. Uses up nothing. */
  app.get('/v1/users/:id/devices', async (q, r) => {
    const id = uuid(q.params.id);
    await partner(me(r), id);
    r.json({ userId: id, devices: (await deviceRows(db, id, me(r), null)).map((d) => ({ ...d, identity: flat(d.identity) })) });
  });
  /** Keys to start encrypted sessions. Each call uses up one-time keys, so it is limited to real chat partners. */
  app.get('/v1/users/:id/keys', async (q, r) => {
    const id = uuid(q.params.id), p = me(r);
    limits.take(`keys:${p.userId}:${id}`, 30, HOUR);
    await partner(p, id);
    const only = q.query.deviceId === undefined ? null : uuid(q.query.deviceId);
    const devices = await db.tx(async (t) => {
      const out = [];
      const key = (x: any) => ({ slot: x.slot, keyId: x.key_id, data: flat(x.data) });
      const cols = `slot, key_id, encode(data, 'base64') AS data`;
      for (const d of await deviceRows(t, id, p, only)) {
        const reusable = await t.rows(`SELECT ${cols} FROM encryption_pre_keys WHERE device_id = $1 AND NOT one_time ORDER BY slot`, [d.deviceId]);
        const oneTime = [];
        for (const { slot } of await t.rows('SELECT DISTINCT slot FROM encryption_pre_keys WHERE device_id = $1 AND one_time ORDER BY slot', [d.deviceId])) {
          const k = await t.one(
            `DELETE FROM encryption_pre_keys WHERE (device_id, one_time, slot, key_id) = (SELECT device_id, one_time, slot, key_id FROM encryption_pre_keys
               WHERE device_id = $1 AND one_time AND slot = $2 ORDER BY created_at, key_id LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING ${cols}`, [d.deviceId, slot]);
          if (k) oneTime.push(key(k));
        }
        out.push({ ...d, identity: flat(d.identity), reusable: reusable.map(key), oneTime });
      }
      return out;
    });
    r.json({ userId: id, devices });
  });

  // --- conversations and messages
  app.get('/v1/conversations', async (_q, r) => { r.json({ conversations: await messages.list(me(r)) }); });
  app.post('/v1/conversations', json, async (q, r) => {
    limits.take(`newchat:${me(r).userId}`, 60, HOUR);
    const c = await messages.open(me(r), parse(z.strictObject({ userId: z.uuid() }), q.body).userId);
    r.status(c.created ? 201 : 200).json(c);
  });
  app.patch('/v1/conversations/:id', json, async (q, r) => {
    const b = parse(z.strictObject({ pinned: z.boolean().optional(), archived: z.boolean().optional(),
      mutedUntil: z.iso.datetime().transform((s) => new Date(s)).nullable().optional(), clear: z.boolean().optional(),
      unread: z.boolean().optional(), remove: z.boolean().optional() }), q.body);
    await messages.updateMember(me(r), uuid(q.params.id), b);
    r.sendStatus(204);
  });
  app.get('/v1/messages/:id/info', async (q, r) => { r.json(await messages.info(me(r), uuid(q.params.id))); });
  app.get('/v1/conversations/:id/messages', async (q, r) => {
    const o = parse(z.object({ before: z.coerce.number().int().min(1).default(Number.MAX_SAFE_INTEGER), limit: z.coerce.number().int().min(1).max(200).default(50) }), q.query);
    r.json({ messages: await messages.history(me(r), uuid(q.params.id), o.before, o.limit) });
  });
  app.post('/v1/messages', json, async (q, r) => {
    limits.take(`send_message:${me(r).userId}`, 120, MIN);
    const m = await messages.send(me(r), parse(sendSchema, q.body));
    r.status(m.duplicate ? 200 : 201).json(m);
  });
  app.delete('/v1/messages/:id', async (q, r) => { await messages.deleteForEveryone(me(r), uuid(q.params.id)); r.sendStatus(204); });
  app.post('/v1/receipts/delivered', json, async (q, r) => { await messages.delivered(me(r), parse(idsSchema, q.body).messageIds); r.sendStatus(204); });
  app.post('/v1/receipts/played', json, async (q, r) => { await messages.played(me(r), parse(idsSchema, q.body).messageIds); r.sendStatus(204); });
  app.post('/v1/receipts/read', json, async (q, r) => { const b = parse(readSchema, q.body); await messages.read(me(r), b.conversationId, b.upToSeq); r.sendStatus(204); });
  app.get('/v1/sync', async (q, r) => { r.json(await messages.sync(me(r), parse(z.coerce.number().int().min(0).default(0), q.query.since))); });

  // --- encrypted attachments
  app.post('/v1/attachments', json, async (q, r) => {
    limits.take(`file:${me(r).userId}`, 200, HOUR);
    const b = parse(z.object({ size: z.number().int().min(1), sha256: b64(32, 32) }), q.body);
    r.status(201).json(await files.create(me(r), b.size, b.sha256));
  });
  app.get('/v1/attachments/:id/status', async (q, r) => { r.json(await files.status(me(r), uuid(q.params.id))); });
  app.patch('/v1/attachments/:id', async (q, r) => {
    r.json(await files.append(me(r), uuid(q.params.id), parse(z.coerce.number().int().min(0), q.headers['upload-offset']), q));
  });
  app.get('/v1/attachments/:id', async (q, r) => {
    const rel = await files.readable(me(r), uuid(q.params.id));
    r.type('application/octet-stream').sendFile(files.path(rel), { cacheControl: false, dotfiles: 'allow' }); // supports Range, so downloads resume
  });
  return finish(app);
}

/** Separate app on a separate port, bound to 127.0.0.1. Reached only through an SSH tunnel. */
export function adminApp({ admin, limits }: Deps) {
  const app = base();
  const json = express.json({ limit: '16kb' });
  app.post('/admin/login', json, async (q, r) => {
    limits.take('admin-login', 20, 15 * 60_000);
    const b = parse(z.object({ username: z.string().max(32), password: z.string().max(200) }), q.body);
    r.json(await admin.login(b.username, b.password));
  });
  const need = (role: Role) => async (q: Request, r: Response, next: NextFunction) => { r.locals.a = await admin.authenticate(bearer(q), role); next(); };
  const actor = (r: Response) => `admin:${r.locals.a.username}`;
  app.post('/admin/logout', need('viewer'), async (q, r) => { await admin.logout(bearer(q)!); r.sendStatus(204); });
  app.get('/admin/users', need('viewer'), async (_q, r) => { r.json({ users: await admin.users() }); });
  app.get('/admin/users/:id/devices', need('viewer'), async (q, r) => { r.json({ devices: await admin.devices(uuid(q.params.id)) }); });
  app.get('/admin/logs', need('viewer'), async (q, r) => { r.json({ logs: await admin.logs(parse(z.coerce.number().int().min(1).max(500).default(100), q.query.limit)) }); });
  app.post('/admin/users', need('operator'), json, async (q, r) => {
    const b = parse(z.object({ phone: z.string().max(24), name: z.string().max(60) }), q.body);
    r.status(201).json(await admin.createUser(b.phone, b.name, actor(r)));
  });
  app.post('/admin/users/:id/code', need('operator'), json, async (q, r) => {
    r.status(201).json(await admin.issueCode(uuid(q.params.id), parse(z.object({ purpose: z.enum(['activate', 'new_device', 'recovery']) }), q.body).purpose, actor(r)));
  });
  app.post('/admin/users/:id/disable', need('operator'), async (q, r) => { await admin.setEnabled(uuid(q.params.id), false, actor(r)); r.sendStatus(204); });
  app.post('/admin/users/:id/enable', need('operator'), async (q, r) => { await admin.setEnabled(uuid(q.params.id), true, actor(r)); r.sendStatus(204); });
  app.delete('/admin/users/:id/devices/:device', need('operator'), async (q, r) => { await admin.revokeDevice(uuid(q.params.id), uuid(q.params.device), actor(r)); r.sendStatus(204); });
  app.delete('/admin/users/:id', need('owner'), async (q, r) => { await admin.deleteUser(uuid(q.params.id), actor(r)); r.sendStatus(204); });
  app.post('/admin/admins', need('owner'), json, async (q, r) => {
    const b = parse(z.object({ username: z.string(), password: z.string().max(200), role: z.enum(['viewer', 'operator', 'owner']) }), q.body);
    await admin.createAdmin(b.username, b.password, b.role, actor(r));
    r.sendStatus(201);
  });
  return finish(app);
}
