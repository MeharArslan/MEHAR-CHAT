import type { Auth } from './auth.js';
import { announceDevices, audit, kick } from './auth.js';
import type { Config } from './config.js';
import type { Db } from './db.js';
import type { Files } from './files.js';
import { ApiError, hashSecret, newCode, newToken, normalizePhone, sha256, verifySecret } from './util.js';

export type Role = 'viewer' | 'operator' | 'owner';
const RANK: Record<Role, number> = { viewer: 0, operator: 1, owner: 2 };
export type AdminPrincipal = { id: string; username: string; role: Role };

/** Account management. No function here can read message content: the server only holds ciphertext. */
export class Admin {
  constructor(private db: Db, private cfg: Config, private auth: Auth, private files: Files) {}

  async createAdmin(username: string, password: string, role: Role, actor: string) {
    if (password.length < 12) throw new ApiError(400, 'password_too_short');
    if (!/^[a-z0-9_.-]{3,32}$/.test(username)) throw new ApiError(400, 'bad_username');
    const r = await this.db.one('INSERT INTO admins (username, password_hash, role) VALUES ($1,$2,$3) ON CONFLICT (username) DO NOTHING RETURNING id', [username, await hashSecret(password), role]);
    if (!r) throw new ApiError(409, 'username_taken');
    await audit(this.db, actor, 'admin.created', username, { role });
  }
  async login(username: string, password: string) {
    const a = await this.db.one(
      `UPDATE admins SET failed_logins = failed_logins + 1, locked_until = CASE WHEN failed_logins + 1 >= 5 THEN now() + interval '15 minutes' ELSE locked_until END
       WHERE username = $1 AND NOT disabled AND (locked_until IS NULL OR locked_until <= now()) RETURNING id, password_hash, role`, [username]);
    if (!(await verifySecret(a?.password_hash, password))) throw new ApiError(401, 'invalid_login');
    const token = newToken();
    await this.db.rows('UPDATE admins SET failed_logins = 0, locked_until = NULL WHERE id = $1', [a.id]);
    await this.db.rows(`INSERT INTO admin_sessions (token_hash, admin_id, expires_at) VALUES ($1,$2, now() + interval '8 hours')`, [sha256(token), a.id]);
    await audit(this.db, `admin:${username}`, 'admin.login', null);
    return { token, role: a.role as Role };
  }
  async logout(token: string) { await this.db.rows('DELETE FROM admin_sessions WHERE token_hash = $1', [sha256(token)]); }
  async authenticate(token: string | undefined, need: Role): Promise<AdminPrincipal> {
    const a = token && (await this.db.one(
      `SELECT a.id, a.username, a.role FROM admin_sessions s JOIN admins a ON a.id = s.admin_id WHERE s.token_hash = $1 AND s.expires_at > now() AND NOT a.disabled`, [sha256(token)]));
    if (!a) throw new ApiError(401, 'unauthorized');
    if (RANK[a.role as Role] < RANK[need]) throw new ApiError(403, 'forbidden');
    return a as AdminPrincipal;
  }

  async createUser(phoneInput: string, name: string, actor: string) {
    const phone = normalizePhone(phoneInput);
    const displayName = name.trim();
    if (!displayName || displayName.length > 60) throw new ApiError(400, 'bad_name');
    const id = await this.db.tx(async (t) => {
      const u = await t.one('INSERT INTO users (phone, phone_hash, display_name) VALUES ($1,$2,$3) ON CONFLICT (phone) DO NOTHING RETURNING id', [phone, sha256(phone), displayName]);
      if (!u) throw new ApiError(409, 'phone_already_registered');
      await t.rows('INSERT INTO user_settings (user_id) VALUES ($1)', [u.id]);
      await audit(t, actor, 'user.created', u.id);
      return u.id as string;
    });
    return { userId: id, phone, ...(await this.issueCode(id, 'activate', actor)) };
  }

  /** Creates the account if needed. Someone who was invited but never joined gets a fresh code; someone who joined is left alone. */
  async invite(phoneInput: string, name: string, actor: string) {
    const phone = normalizePhone(phoneInput);
    const u = await this.db.one('SELECT id, status FROM users WHERE phone = $1', [phone]);
    if (!u) return this.createUser(phone, name, actor);
    if (u.status !== 'pending') throw new ApiError(409, u.status === 'disabled' ? 'user_disabled' : 'already_joined');
    return { userId: u.id as string, phone, ...(await this.issueCode(u.id, 'activate', actor)) };
  }
  async setInviter(userId: string, on: boolean, actor: string) {
    await this.db.rows('UPDATE users SET can_invite = $2 WHERE id = $1', [userId, on]);
    await audit(this.db, actor, on ? 'inviter.on' : 'inviter.off', userId);
  }

  async setSpecial(userId: string, on: boolean, actor: string) {
    await this.db.tx(async (t) => {
      await t.rows('UPDATE users SET special_privacy = $2 WHERE id = $1', [userId, on]);
      if (!on) await t.rows('UPDATE user_settings SET online_visible = last_seen_visible, typing_visible = true WHERE user_id = $1', [userId]);
      await audit(t, actor, on ? 'special.on' : 'special.off', userId);
    });
  }

  /** The code is shown once and stored only as a hash. A new code cancels the previous one. */
  async issueCode(userId: string, purpose: 'activate' | 'new_device' | 'recovery', actor: string) {
    const code = newCode();
    return this.db.tx(async (t) => {
      const u = await t.one('SELECT status FROM users WHERE id = $1 FOR UPDATE', [userId]);
      if (!u || u.status === 'deleted') throw new ApiError(404, 'user_not_found');
      if (u.status === 'disabled') throw new ApiError(409, 'user_disabled');
      if ((u.status === 'pending') !== (purpose === 'activate')) throw new ApiError(409, 'wrong_code_purpose');
      await t.rows('DELETE FROM activation_codes WHERE user_id = $1 AND used_at IS NULL', [userId]);
      const r = await t.one(
        `INSERT INTO activation_codes (user_id, purpose, code_hash, expires_at) VALUES ($1,$2,$3, now() + $4 * interval '1 hour') RETURNING expires_at`,
        [userId, purpose, sha256(code), Math.min(24, this.cfg.CODE_TTL_HOURS)]);
      await t.rows('DELETE FROM code_requests WHERE phone = (SELECT phone FROM users WHERE id = $1)', [userId]);
      await audit(t, actor, `code.${purpose}`, userId);
      return { code, purpose, expiresAt: r.expires_at as Date };
    });
  }

  async setEnabled(userId: string, enabled: boolean, actor: string) {
    await this.db.tx(async (t) => {
      const r = await t.one(
        enabled ? `UPDATE users SET status = CASE WHEN pin_hash IS NULL THEN 'pending' ELSE 'active' END WHERE id = $1 AND status = 'disabled' RETURNING id`
          : `UPDATE users SET status = 'disabled' WHERE id = $1 AND status IN ('pending','active') RETURNING id`, [userId]);
      if (!r) throw new ApiError(404, 'user_not_found');
      if (!enabled) {
        await t.rows('UPDATE authentication_sessions SET revoked_at = now() WHERE revoked_at IS NULL AND device_id IN (SELECT id FROM devices WHERE user_id = $1)', [userId]);
        await kick(t, { user: userId });
      }
      await audit(t, actor, enabled ? 'user.enabled' : 'user.disabled', userId);
    });
  }

  async revokeDevice(userId: string, deviceId: string, actor: string) {
    await this.db.tx(async (t) => {
      if (!(await this.auth.revokeDevices(t, userId, deviceId))) throw new ApiError(404, 'device_not_found');
      await announceDevices(t, userId);
      await audit(t, actor, 'device.revoked', deviceId);
    });
  }

  async deleteUser(userId: string, actor: string) { await this.files.remove(await this.auth.deleteAccount(userId, actor)); }

  users() {
    return this.db.rows(
      `SELECT u.id, u.phone, u.display_name AS name, u.status, u.can_invite AS inviter, u.special_privacy AS special, u.created_at AS "createdAt", u.last_seen_at AS "lastSeenAt",
         (SELECT count(*)::int FROM devices d WHERE d.user_id = u.id AND d.revoked_at IS NULL) AS devices
       FROM users u WHERE u.status <> 'deleted' ORDER BY u.created_at`);
  }
  devices(userId: string) {
    return this.db.rows(`SELECT id, name, created_at AS "createdAt", last_active_at AS "lastActiveAt", revoked_at AS "revokedAt" FROM devices WHERE user_id = $1 ORDER BY created_at`, [userId]);
  }
  logs(limit: number) { return this.db.rows('SELECT created_at AS at, actor, action, subject, detail FROM audit_logs ORDER BY id DESC LIMIT $1', [limit]); }
  async userIdByPhone(phone: string) {
    const u = await this.db.one('SELECT id FROM users WHERE phone = $1', [normalizePhone(phone)]);
    if (!u) throw new ApiError(404, 'user_not_found');
    return u.id as string;
  }
}
