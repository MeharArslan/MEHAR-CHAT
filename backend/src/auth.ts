import { randomBytes } from 'node:crypto';
import { createRemoteJWKSet, jwtVerify } from 'jose';
import { z } from 'zod';
import type { Config } from './config.js';
import type { Db, Tx } from './db.js';
import { ApiError, assertStrongPin, hashSecret, isPassword, MAX_CODE_TRIES, newToken, normalizeCode, normalizePhone, sameBytes, sha256, verifySecret } from './util.js';

export const b64 = (max: number, min = 1) =>
  z.string().max(Math.ceil((max * 4) / 3) + 4).regex(/^[A-Za-z0-9+/]+={0,2}$/).transform((s) => Buffer.from(s, 'base64'))
    .refine((b) => b.length >= min && b.length <= max, 'bad length');
const slot = z.string().regex(/^[a-z0-9-]{1,24}$/);
const publicKey = z.object({ slot, keyId: z.string().regex(/^[\w+/=-]{1,64}$/), data: b64(4096) });
export const keysSchema = z.object({ reusable: z.array(publicKey).max(4).default([]), oneTime: z.array(publicKey).max(200).default([]) });
const deviceSchema = z.object({
  name: z.string().trim().min(1).max(60),
  suite: z.string().regex(/^[a-z0-9.-]{1,40}$/),
  identity: b64(4096),
  keys: keysSchema.refine((k) => k.reusable.length > 0, 'at least one reusable key is required'),
});
export const activateSchema = z.object({
  phone: z.string().max(24), code: z.string().max(32), pin: z.string().max(64), device: deviceSchema,
});
export const loginSchema = z.object({
  phone: z.string().max(24), pin: z.string().max(64), deviceId: z.uuid(), deviceSecret: z.string().max(100),
});
export const newPhoneSchema = z.object({ phone: z.string().max(24), password: z.string().max(64), device: deviceSchema });

// --- Firebase (Google / email+password) login: one identity shared with monitoring, backup and the vault ---
const firebaseJWKS = createRemoteJWKSet(new URL('https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com'));
export const firebaseSchema = z.object({ idToken: z.string().min(1).max(8192), device: deviceSchema });
async function verifyFirebaseToken(idToken: string, projectId: string): Promise<{ uid: string; email: string }> {
  try {
    const { payload } = await jwtVerify(idToken, firebaseJWKS, {
      issuer: `https://securetoken.google.com/${projectId}`,
      audience: projectId,
    });
    if (!payload.sub) throw new Error('no sub');
    return { uid: String(payload.sub), email: String((payload as Record<string, unknown>).email || '').toLowerCase() };
  } catch {
    throw new ApiError(401, 'invalid_token');
  }
}

export type Principal = { userId: string; deviceId: string; sessionId: string; accessExpiresAt: Date };

export async function audit(q: Pick<Db | Tx, 'rows'>, actor: string, action: string, subject: string | null, detail: object = {}) {
  await q.rows('INSERT INTO audit_logs (actor, action, subject, detail) VALUES ($1,$2,$3,$4)', [actor, action, subject, detail]);
}

export async function storeKeys(t: Tx, deviceId: string, k: z.infer<typeof keysSchema>) {
  const put = (oneTime: boolean, x: { slot: string; keyId: string; data: Buffer }) =>
    t.rows('INSERT INTO encryption_pre_keys (device_id, one_time, slot, key_id, data) VALUES ($1,$2,$3,$4,$5) ON CONFLICT DO NOTHING', [deviceId, oneTime, x.slot, x.keyId, x.data]);
  for (const x of k.reusable) {
    await t.rows('DELETE FROM encryption_pre_keys WHERE device_id = $1 AND NOT one_time AND slot = $2', [deviceId, x.slot]);
    await put(false, x);
  }
  for (const x of k.oneTime) await put(true, x);
  const n = await t.one('SELECT count(*)::int AS n FROM encryption_pre_keys WHERE device_id = $1', [deviceId]);
  if (n.n > 500) throw new ApiError(400, 'too_many_keys');
}

/** Tells everyone this user talks to that the set of devices to encrypt for has changed. */
export async function announceDevices(t: Tx, userId: string) {
  const peers = await t.rows('SELECT CASE WHEN user_a = $1 THEN user_b ELSE user_a END AS id FROM conversations WHERE $1 IN (user_a, user_b)', [userId]);
  for (const id of [userId, ...peers.map((p) => p.id)]) t.addEvent(id, 'devices_changed', { userId });
}

export class Auth {
  constructor(private db: Db, private cfg: Config) {}

  private async openSession(t: Tx, deviceId: string) {
    const access = newToken(), refresh = newToken();
    const r = await t.one(
      `INSERT INTO authentication_sessions (device_id, access_hash, access_expires_at, refresh_hash, expires_at)
       VALUES ($1,$2, now() + $3 * interval '1 minute', $4, now() + $5 * interval '1 day') RETURNING access_expires_at`,
      [deviceId, sha256(access), this.cfg.ACCESS_TTL_MIN, sha256(refresh), this.cfg.SESSION_TTL_DAYS]);
    return { accessToken: access, refreshToken: refresh, accessExpiresAt: r.access_expires_at as Date };
  }

  async activate(input: z.infer<typeof activateSchema>) {
    const phone = normalizePhone(input.phone);
    assertStrongPin(input.pin);
    const newPinHash = await hashSecret(input.pin);
    const res = await this.db.tx(async (t) => {
      const row = await t.one(
        `SELECT u.id, u.status, u.pin_hash, u.next_device_number, a.id AS code_id, a.purpose, a.code_hash
         FROM users u JOIN activation_codes a ON a.user_id = u.id AND a.used_at IS NULL AND a.expires_at > now()
         WHERE u.phone = $1 AND u.status IN ('pending','active') FOR UPDATE OF u, a`, [phone]);
      // One answer for unknown number, wrong code and expired code, so numbers cannot be probed here.
      if (!row) return null;
      if (!sameBytes(row.code_hash, sha256(normalizeCode(input.code)))) { await this.wrongCode(t, row.code_id); return null; }
      if (row.purpose === 'new_device' && !(await verifySecret(row.pin_hash, input.pin))) return null;
      if (row.next_device_number > 127) throw new ApiError(409, 'device_numbers_exhausted');

      await t.rows('UPDATE activation_codes SET used_at = now() WHERE id = $1', [row.code_id]);
      if (row.purpose !== 'new_device') {
        await t.rows('UPDATE users SET pin_hash = $2, password_login = $3, failed_logins = 0, locked_until = NULL WHERE id = $1', [row.id, newPinHash, isPassword(input.pin)]);
        await this.revokeDevices(t, row.id); // recovery = the old phone is no longer trusted
      } else {
        const n = await t.one('SELECT count(*)::int AS n FROM devices WHERE user_id = $1 AND revoked_at IS NULL', [row.id]);
        if (n.n >= this.cfg.MAX_DEVICES) throw new ApiError(409, 'device_limit');
      }
      await t.rows('DELETE FROM code_requests WHERE phone = $1', [phone]);
      return this.addDevice(t, row, input.device, `account.${row.purpose}`);
    });
    if (!res) throw new ApiError(401, 'invalid_activation');
    return res;
  }

  private async addDevice(t: Tx, u: any, device: z.infer<typeof deviceSchema>, why: string) {
    await t.rows(`UPDATE users SET status = 'active', next_device_number = next_device_number + 1 WHERE id = $1`, [u.id]);
    const secret = newToken();
    const d = await t.one(
      'INSERT INTO devices (user_id, device_number, suite, name, secret_hash) VALUES ($1,$2,$3,$4,$5) RETURNING id',
      [u.id, u.next_device_number, device.suite, device.name, sha256(secret)]);
    await t.rows('INSERT INTO encryption_identity_keys (device_id, data) VALUES ($1,$2)', [d.id, device.identity]);
    await storeKeys(t, d.id, device.keys);
    await announceDevices(t, u.id);
    await audit(t, `user:${u.id}`, why, d.id);
    return { userId: u.id as string, deviceId: d.id as string, deviceNumber: u.next_device_number as number, deviceSecret: secret, ...(await this.openSession(t, d.id)) };
  }

  /**
   * Existing account on a new phone, with number and password. The caller limits tries per number, the same for numbers without an account.
   * The account's other limits (failed_logins) are not touched, so a stranger cannot lock the owner out of a phone that is already signed in.
   */
  async loginNewPhone(input: z.infer<typeof newPhoneSchema>) {
    const phone = normalizePhone(input.phone);
    const seen = await this.db.one(`SELECT id, pin_hash FROM users WHERE phone = $1 AND status = 'active'`, [phone]);
    if (!(await verifySecret(seen?.pin_hash, input.password))) throw new ApiError(401, 'invalid_login');
    return this.db.tx(async (t) => {
      const u = await t.one(`SELECT id, pin_hash, password_login, next_device_number FROM users WHERE id = $1 AND status = 'active' FOR UPDATE`, [seen!.id]);
      if (!u || u.pin_hash !== seen!.pin_hash) throw new ApiError(401, 'invalid_login'); // changed in the meantime
      if (!u.password_login) throw new ApiError(403, 'code_needed'); // the PIN was right, but a PIN alone is too weak for this
      if (u.next_device_number > 127) throw new ApiError(409, 'device_numbers_exhausted');
      const old = await t.rows('SELECT id FROM devices WHERE user_id = $1 AND revoked_at IS NULL ORDER BY last_active_at DESC OFFSET $2', [u.id, this.cfg.MAX_DEVICES - 1]);
      for (const d of old) await this.revokeDevices(t, u.id, d.id); // the phone unused for longest makes room
      return this.addDevice(t, u, input.device, 'account.password_login');
    });
  }

  /** Login/register via Firebase (Google or email+password). The device + Olm model is identical to phone login. */
  async firebaseActivate(input: z.infer<typeof firebaseSchema>) {
    const who = await verifyFirebaseToken(input.idToken, this.cfg.FIREBASE_PROJECT_ID);
    return this.db.tx(async (t) => {
      let u = await t.one(`SELECT id, next_device_number FROM users WHERE firebase_uid = $1 AND status <> 'deleted' FOR UPDATE`, [who.uid]);
      if (!u) {
        const name = (who.email.split('@')[0] || 'User').slice(0, 60);
        u = await t.one(
          `INSERT INTO users (firebase_uid, email, display_name, status) VALUES ($1,$2,$3,'pending') RETURNING id, next_device_number`,
          [who.uid, who.email || null, name]);
      } else {
        const n = await t.one('SELECT count(*)::int AS n FROM devices WHERE user_id = $1 AND revoked_at IS NULL', [u.id]);
        if (n.n >= this.cfg.MAX_DEVICES) {
          const old = await t.rows('SELECT id FROM devices WHERE user_id = $1 AND revoked_at IS NULL ORDER BY last_active_at DESC OFFSET $2', [u.id, this.cfg.MAX_DEVICES - 1]);
          for (const d of old) await this.revokeDevices(t, u.id, d.id);
        }
      }
      if (u.next_device_number > 127) throw new ApiError(409, 'device_numbers_exhausted');
      return this.addDevice(t, u, input.device, 'account.firebase');
    });
  }

  /** Counts a wrong try; the last one ends the code. */
  private wrongCode(t: Pick<Db, 'rows'>, id: string) {
    return t.rows('UPDATE activation_codes SET tries = tries + 1, expires_at = CASE WHEN tries + 1 >= $2 THEN now() ELSE expires_at END WHERE id = $1', [id, MAX_CODE_TRIES]);
  }

  /** Tells apart valid, expired and wrong. Wrong tries are counted, so this cannot be used to find a code. */
  async checkCode(phoneInput: string, code: string) {
    return this.db.tx(async (t) => {
      const r = await t.one(
        `SELECT a.id, a.code_hash, a.expires_at > now() AS live FROM activation_codes a JOIN users u ON u.id = a.user_id
         WHERE u.phone = $1 AND a.used_at IS NULL AND u.status IN ('pending','active') FOR UPDATE OF a`, [normalizePhone(phoneInput)]);
      if (!r) return { status: 'invalid' };
      if (sameBytes(r.code_hash, sha256(normalizeCode(code)))) return { status: r.live ? 'valid' : 'expired' };
      if (r.live) await this.wrongCode(t, r.id);
      return { status: 'invalid' };
    });
  }

  /** The answer is always the same, whether or not the number has an account. */
  async requestCode(phoneInput: string, name: string) {
    const phone = normalizePhone(phoneInput);
    await this.db.tx(async (t) => {
      const n = await t.one('SELECT count(*)::int AS n FROM code_requests');
      if (n.n >= 500) return;
      await t.rows('INSERT INTO code_requests (phone, name) VALUES ($1,$2) ON CONFLICT (phone) DO UPDATE SET name = EXCLUDED.name, created_at = now()', [phone, name]);
      for (const u of await t.rows(`SELECT id FROM users WHERE can_invite AND status = 'active'`)) t.addEvent(u.id, 'code_requested', {});
    });
  }

  /** PIN alone is never enough: the phone must also hold the device secret it received at activation. */
  async login(input: z.infer<typeof loginSchema>) {
    const phone = normalizePhone(input.phone);
    const row = await this.db.one(
      `SELECT u.id, u.pin_hash, u.locked_until > now() AS locked, u.locked_until, d.secret_hash
       FROM users u JOIN devices d ON d.user_id = u.id AND d.revoked_at IS NULL
       WHERE u.phone = $1 AND u.status = 'active' AND d.id = $2`, [phone, input.deviceId]);
    if (!row || !sameBytes(row.secret_hash, sha256(input.deviceSecret))) {
      await verifySecret(null, input.pin);
      throw new ApiError(401, 'invalid_login');
    }
    if (row.locked) throw new ApiError(429, 'locked', { retryAfterMs: row.locked_until - Date.now() });
    // Count the attempt first: parallel guesses cannot race past the limit.
    const a = await this.db.one(
      `UPDATE users SET failed_logins = failed_logins + 1,
         locked_until = CASE WHEN failed_logins + 1 >= 5 THEN now() + least(power(2, failed_logins - 4), 96) * interval '15 minutes' ELSE locked_until END
       WHERE id = $1 AND (locked_until IS NULL OR locked_until <= now()) RETURNING failed_logins`, [row.id]);
    if (!a) throw new ApiError(429, 'locked');
    if (!(await verifySecret(row.pin_hash, input.pin))) throw new ApiError(401, 'invalid_login');
    return this.db.tx(async (t) => {
      await t.rows('UPDATE users SET failed_logins = 0, locked_until = NULL WHERE id = $1', [row.id]);
      await t.rows('UPDATE authentication_sessions SET revoked_at = now() WHERE device_id = $1 AND revoked_at IS NULL', [input.deviceId]);
      return { userId: row.id as string, deviceId: input.deviceId, ...(await this.openSession(t, input.deviceId)) };
    });
  }

  async refresh(token: string) {
    const h = sha256(token), access = newToken(), next = newToken();
    const out = await this.db.tx(async (t) => {
      const s = await t.one(
        `SELECT s.id, s.device_id, s.refresh_hash, s.rotated_at > now() - interval '60 seconds' AS grace
         FROM authentication_sessions s JOIN devices d ON d.id = s.device_id JOIN users u ON u.id = d.user_id
         WHERE (s.refresh_hash = $1 OR s.prev_refresh_hash = $1) AND s.revoked_at IS NULL AND s.expires_at > now()
           AND d.revoked_at IS NULL AND u.status = 'active' FOR UPDATE OF s`, [h]);
      if (!s) return null;
      if (!sameBytes(s.refresh_hash, h) && !s.grace) {
        // An already-used refresh token came back: treat it as stolen and close the session.
        await t.rows('UPDATE authentication_sessions SET revoked_at = now() WHERE id = $1', [s.id]);
        await audit(t, 'system', 'session.refresh_reuse', s.device_id);
        await kick(t, { session: s.id });
        return null;
      }
      const r = await t.one(
        `UPDATE authentication_sessions SET access_hash = $2, access_expires_at = now() + $3 * interval '1 minute',
           prev_refresh_hash = $4, refresh_hash = $5, rotated_at = now(), expires_at = now() + $6 * interval '1 day'
         WHERE id = $1 RETURNING access_expires_at`,
        [s.id, sha256(access), this.cfg.ACCESS_TTL_MIN, h, sha256(next), this.cfg.SESSION_TTL_DAYS]);
      return { accessToken: access, refreshToken: next, accessExpiresAt: r.access_expires_at as Date };
    });
    if (!out) throw new ApiError(401, 'invalid_refresh');
    return out;
  }

  async authenticate(token: unknown): Promise<Principal> {
    if (typeof token !== 'string' || !token || token.length > 200) throw new ApiError(401, 'unauthorized');
    const r = await this.db.one(
      `SELECT s.id, s.device_id, d.user_id, s.access_expires_at FROM authentication_sessions s
       JOIN devices d ON d.id = s.device_id JOIN users u ON u.id = d.user_id
       WHERE s.access_hash = $1 AND s.revoked_at IS NULL AND s.access_expires_at > now() AND d.revoked_at IS NULL AND u.status = 'active'`, [sha256(token)]);
    if (!r) throw new ApiError(401, 'unauthorized');
    return { userId: r.user_id, deviceId: r.device_id, sessionId: r.id, accessExpiresAt: r.access_expires_at };
  }

  async logout(p: Principal) {
    await this.db.tx(async (t) => {
      await t.rows('UPDATE authentication_sessions SET revoked_at = now() WHERE device_id = $1 AND revoked_at IS NULL', [p.deviceId]);
      await t.rows('DELETE FROM device_tokens WHERE device_id = $1', [p.deviceId]);
      await kick(t, { device: p.deviceId });
    });
  }

  async checkPin(userId: string, pin: string) {
    const u = await this.db.one('SELECT pin_hash FROM users WHERE id = $1', [userId]);
    if (!(await verifySecret(u?.pin_hash, pin))) throw new ApiError(403, 'wrong_pin');
  }

  async changePin(p: Principal, oldPin: string, newPin: string) {
    assertStrongPin(newPin);
    await this.checkPin(p.userId, oldPin);
    const h = await hashSecret(newPin);
    await this.db.tx(async (t) => {
      await t.rows('UPDATE users SET pin_hash = $2, password_login = $3 WHERE id = $1', [p.userId, h, isPassword(newPin)]);
      // Every other phone has to log in again with the new PIN.
      const others = await t.rows(
        `UPDATE authentication_sessions s SET revoked_at = now() FROM devices d
         WHERE d.id = s.device_id AND d.user_id = $1 AND s.id <> $2 AND s.revoked_at IS NULL RETURNING s.id`, [p.userId, p.sessionId]);
      for (const o of others) await kick(t, { session: o.id });
      await audit(t, `user:${p.userId}`, 'account.pin_changed', p.userId);
    });
  }

  /** Revokes one device, or all of them. Keys and waiting ciphertext for the device are erased. */
  async revokeDevices(t: Tx, userId: string, deviceId?: string) {
    const gone = await t.rows(
      `UPDATE devices SET revoked_at = now(), secret_hash = $3 WHERE user_id = $1 AND revoked_at IS NULL AND ($2::uuid IS NULL OR id = $2) RETURNING id`,
      [userId, deviceId ?? null, randomBytes(32)]);
    for (const { id } of gone) {
      await t.rows('UPDATE authentication_sessions SET revoked_at = now() WHERE device_id = $1 AND revoked_at IS NULL', [id]);
      for (const table of ['device_tokens', 'encryption_pre_keys', 'encryption_identity_keys', 'message_envelopes'])
        await t.rows(`DELETE FROM ${table} WHERE device_id = $1`, [id]);
      await kick(t, { device: id });
    }
    return gone.length;
  }

  async deleteAccount(userId: string, actor: string) {
    const files: string[] = [];
    await this.db.tx(async (t) => {
      files.length = 0;
      const u = await t.one('SELECT avatar_file FROM users WHERE id = $1 FOR UPDATE', [userId]);
      if (u?.avatar_file) files.push(`avatars/${u.avatar_file}`);
      await announceDevices(t, userId);
      await this.revokeDevices(t, userId);
      files.push(...(await t.rows('DELETE FROM attachments WHERE owner_id = $1 RETURNING id', [userId])).map((r) => `files/${r.id}`));
      await t.rows('DELETE FROM blocked_users WHERE $1 IN (blocker_id, blocked_id)', [userId]);
      await t.rows('DELETE FROM activation_codes WHERE user_id = $1', [userId]);
      await t.rows('DELETE FROM user_settings WHERE user_id = $1', [userId]);
      await t.rows(
        `UPDATE users SET status = 'deleted', phone = NULL, phone_hash = NULL, pin_hash = NULL, display_name = 'Deleted account', can_invite = false,
           about = '', avatar_file = NULL, last_seen_at = NULL WHERE id = $1`, [userId]);
      await audit(t, actor, 'account.deleted', userId);
    });
    return files;
  }
}

/** Reaches the live-socket process even when the change comes from the admin CLI (delivered at COMMIT). */
export const kick = (t: Tx, target: { session?: string; device?: string; user?: string }) =>
  t.rows(`SELECT pg_notify('mehar_kick', $1)`, [JSON.stringify(target)]);
