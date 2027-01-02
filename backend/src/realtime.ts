import type { Server as HttpServer } from 'node:http';
import pg from 'pg';
import { Server, type Socket } from 'socket.io';
import { z } from 'zod';
import type { Auth, Principal } from './auth.js';
import type { Config } from './config.js';
import type { Db } from './db.js';
import { idsSchema, NOT_BLOCKED, readSchema, sendSchema, type Messages } from './messages.js';
import type { Push } from './push.js';
import { ApiError, log, type RateLimiter } from './util.js';

type Ack = (r: object) => void;

export class Realtime {
  readonly io: Server;
  private listener?: pg.Client;
  private closed = false;
  private timers = new Set<NodeJS.Timeout>();

  constructor(http: HttpServer, private db: Db, private auth: Auth, private messages: Messages, private push: Push, private limits: RateLimiter, private cfg: Config) {
    this.io = new Server(http, { path: '/socket.io', maxHttpBufferSize: 1_000_000, pingInterval: 25_000, pingTimeout: 20_000, serveClient: false });
    db.emit = (e) => { this.io.to(e.room).emit(e.event, e.data); };
    messages.onStored = (devices, id, kind) => this.pushSoon(devices, id, kind);
    // Nothing is processed until the token is checked.
    this.io.use(async (s, next) => {
      try {
        limits.take(`sock:${clientIp(s)}`, 120, 60_000);
        s.data.p = await auth.authenticate(s.handshake.auth?.token);
        next();
      } catch (e) { next(new Error(e instanceof ApiError ? e.code : 'server_error')); }
    });
    this.io.on('connection', (s) => this.connected(s));
  }

  /** No socket: push at once. Socket open: push only if the phone does not confirm the message in time. */
  private pushSoon(devices: string[], messageId: string, kind: string) {
    if (!this.push.enabled) return;
    for (const d of devices) {
      const online = this.io.sockets.adapter.rooms.has(`device:${d}`);
      if (!online) { void this.push.wake(d); continue; }
      const t = setTimeout(async () => {
        this.timers.delete(t);
        try {
          if (await this.db.one('SELECT 1 FROM message_envelopes WHERE message_id = $1 AND device_id = $2', [messageId, d])) await this.push.wake(d);
        } catch (e) { log('error', 'push_check_failed', { kind, reason: (e as Error).name }); }
      }, this.cfg.PUSH_FALLBACK_MS);
      this.timers.add(t);
    }
  }

  /** Online = the app is on somebody's screen. A phone that only stays connected to receive messages does not count. */
  isOnline(userId: string) {
    for (const id of this.io.sockets.adapter.rooms.get(`user:${userId}`) ?? []) if (this.io.sockets.sockets.get(id)?.data.front) return true;
    return false;
  }

  /** People allowed to see this user's presence: chat partners only, no blocks, and both sides must share. */
  private audience(userId: string, field: 'online_visible' | 'last_seen_visible') {
    return this.db.rows(
      `SELECT ps.user_id AS id FROM conversations c
       JOIN user_settings ps ON ps.user_id = CASE WHEN c.user_a = $1 THEN c.user_b ELSE c.user_a END
       JOIN user_settings ms ON ms.user_id = $1
       WHERE $1 IN (c.user_a, c.user_b) AND ms.${field} <> 'nobody' AND ps.${field} <> 'nobody'
         AND NOT EXISTS (SELECT 1 FROM blocked_users b WHERE (b.blocker_id = $1 AND b.blocked_id = ps.user_id) OR (b.blocker_id = ps.user_id AND b.blocked_id = $1))`, [userId]);
  }

  async presenceOf(viewer: string, target: string) {
    const sees = async (f: 'online_visible' | 'last_seen_visible') => (await this.audience(target, f)).some((r) => r.id === viewer);
    const [on, seen] = await Promise.all([sees('online_visible'), sees('last_seen_visible')]);
    const u = seen ? await this.db.one('SELECT last_seen_at FROM users WHERE id = $1', [target]) : undefined;
    return { userId: target, online: on ? this.isOnline(target) : null, lastSeenAt: u?.last_seen_at ?? null };
  }

  /** ICE servers handed to each caller/callee so WebRTC can traverse NAT. STUN always; TURN relay only if configured. */
  private iceServers() {
    const split = (s?: string) => (s ?? '').split(',').map((x) => x.trim()).filter(Boolean);
    const servers: Array<{ urls: string[]; username?: string; credential?: string }> = [{ urls: split(this.cfg.STUN_URLS) }];
    const turn = split(this.cfg.TURN_URLS);
    if (turn.length) servers.push({ urls: turn, username: this.cfg.TURN_USERNAME, credential: this.cfg.TURN_PASSWORD });
    return servers;
  }

  private async broadcastPresence(userId: string, online: boolean) {
    const [on, seen] = await Promise.all([this.audience(userId, 'online_visible'), this.audience(userId, 'last_seen_visible')]);
    const seenIds = new Set(seen.map((r) => r.id));
    const u = online ? undefined : await this.db.one('SELECT last_seen_at FROM users WHERE id = $1', [userId]);
    for (const { id } of on)
      this.io.to(`user:${id}`).emit(online ? 'user_online' : 'user_offline', { userId, ...(online ? {} : { lastSeenAt: seenIds.has(id) ? (u?.last_seen_at ?? null) : null }) });
  }

  private connected(s: Socket) {
    const p = s.data.p as Principal;
    const wasOnline = this.isOnline(p.userId);
    s.data.front = s.handshake.auth?.front !== false && s.handshake.auth?.front !== 'false';
    s.join([`user:${p.userId}`, `device:${p.deviceId}`, `session:${p.sessionId}`]);
    let expiry: NodeJS.Timeout;
    const arm = (until: Date) => {
      clearTimeout(expiry);
      expiry = setTimeout(() => { s.emit('token_expired'); s.disconnect(true); }, Math.max(0, Math.min(until.getTime() - Date.now(), 2 ** 31 - 1)));
    };
    arm(p.accessExpiresAt);
    const guard = (work: () => Promise<unknown>) => work().catch((e) => log('error', 'presence_failed', { reason: (e as Error).name }));
    guard(async () => {
      await this.db.rows('UPDATE devices SET last_active_at = now() WHERE id = $1', [p.deviceId]);
      if (!wasOnline && this.isOnline(p.userId)) await this.broadcastPresence(p.userId, true);
    });
    const left = () => {
      if (this.closed || this.isOnline(p.userId)) return;
      void guard(async () => {
        await this.db.rows(`UPDATE users SET last_seen_at = now() WHERE id = $1 AND status = 'active'`, [p.userId]);
        if (!this.isOnline(p.userId)) await this.broadcastPresence(p.userId, false);
      });
    };
    s.emit('ready', { userId: p.userId, deviceId: p.deviceId });

    const on = <T>(event: string, schema: z.ZodType<T>, perMin: number, fn: (d: T) => Promise<object | void>) =>
      s.on(event, async (data: unknown, ack?: Ack) => {
        const reply: Ack = typeof ack === 'function' ? ack : () => {};
        try {
          this.limits.take(`${event}:${p.userId}`, perMin, 60_000);
          const d = schema.safeParse(data);
          if (!d.success) throw new ApiError(400, 'bad_request');
          reply({ ok: true, ...(await fn(d.data)) });
        } catch (e) {
          if (e instanceof ApiError) return reply({ ok: false, error: e.code, ...e.extra });
          log('error', 'socket_event_failed', { event, reason: (e as Error).name, code: (e as any).code });
          reply({ ok: false, error: 'server_error' });
        }
      });

    // Extends a live connection after a token refresh. Only for the same device.
    on('authenticate', z.object({ token: z.string() }), 30, async ({ token }) => {
      const n = await this.auth.authenticate(token);
      if (n.deviceId !== p.deviceId) throw new ApiError(401, 'unauthorized');
      arm(n.accessExpiresAt);
    });
    on('send_message', sendSchema, 120, async (d) => {
      const r = await this.messages.send(p, d);
      s.emit('message_ack', r);
      return r;
    });
    on('front', z.object({ on: z.boolean() }), 120, async (d) => {
      if (s.data.front === d.on) return;
      const was = this.isOnline(p.userId); s.data.front = d.on;
      if (!d.on) left(); else if (!was) await this.broadcastPresence(p.userId, true);
    });
    on('message_delivered', idsSchema, 600, (d) => this.messages.delivered(p, d.messageIds));
    on('message_read', readSchema, 600, (d) => this.messages.read(p, d.conversationId, d.upToSeq));
    on('presence', z.object({ userId: z.uuid() }), 120, async (d) => ({ presence: await this.presenceOf(p.userId, d.userId) }));
    for (const event of ['typing_start', 'typing_stop'] as const)
      on(event, z.object({ conversationId: z.uuid(), what: z.enum(['text', 'audio']).default('text') }), 120, async (d) => {
        const c = await this.messages.conversation(this.db, d.conversationId, p.userId);
        // Shown only to someone who may also see "online"; that rule includes blocking.
        if ((await this.db.one('SELECT typing_visible AS ok FROM user_settings WHERE user_id = $1', [p.userId]))?.ok && (await this.audience(p.userId, 'online_visible')).some((r) => r.id === c.peerId))
          this.io.to(`user:${c.peerId}`).emit(event, { conversationId: c.id, userId: p.userId, what: d.what });
      });

    // ---- Calling (WebRTC signaling relay) ----
    // A call lives between the two users of a conversation, identified by a callId the caller mints.
    // The server only validates membership/blocks and relays; the media itself is peer-to-peer (WebRTC).
    const callConv = (conversationId: string) => this.messages.conversation(this.db, conversationId, p.userId);

    on('call_invite', z.object({ conversationId: z.uuid(), callId: z.uuid(), media: z.enum(['audio', 'video']) }), 30, async (d) => {
      const c = await callConv(d.conversationId);
      const ok = await this.db.one(`SELECT 1 WHERE ${NOT_BLOCKED('$1', '$2')}`, [p.userId, c.peerId]);
      if (!ok) throw new ApiError(403, 'blocked');
      this.io.to(`user:${c.peerId}`).emit('call_incoming', { callId: d.callId, conversationId: c.id, fromUserId: p.userId, media: d.media });
      // Wake closed apps so the phone can ring even when the peer is offline.
      for (const dev of await this.db.rows('SELECT id FROM devices WHERE revoked_at IS NULL AND user_id = $1', [c.peerId]))
        if (!this.io.sockets.adapter.rooms.has(`device:${dev.id}`)) void this.push.wake(dev.id as string);
      return { ice: this.iceServers() };
    });

    on('call_signal', z.object({ conversationId: z.uuid(), callId: z.uuid(), data: z.record(z.string(), z.unknown()) }), 1200, async (d) => {
      const c = await callConv(d.conversationId);
      this.io.to(`user:${c.peerId}`).emit('call_signal', { callId: d.callId, conversationId: c.id, fromUserId: p.userId, data: d.data });
    });

    on('call_accept', z.object({ conversationId: z.uuid(), callId: z.uuid() }), 60, async (d) => {
      const c = await callConv(d.conversationId);
      this.io.to(`user:${c.peerId}`).emit('call_accepted', { callId: d.callId, conversationId: c.id, fromUserId: p.userId });
      return { ice: this.iceServers() };
    });

    for (const ev of ['call_decline', 'call_end', 'call_cancel', 'call_busy'] as const)
      on(ev, z.object({ conversationId: z.uuid(), callId: z.uuid(), reason: z.string().max(40).optional() }), 120, async (d) => {
        const c = await callConv(d.conversationId);
        this.io.to(`user:${c.peerId}`).emit('call_ended', { callId: d.callId, conversationId: c.id, fromUserId: p.userId, event: ev, reason: d.reason ?? null });
      });

    s.on('disconnect', () => {
      clearTimeout(expiry);
      if (s.data.front) left(); // a silent connection that ends changes nothing for others
    });
  }

  /** Listens for revocations made anywhere (API, admin API, CLI) and cuts those sockets immediately. */
  async listen(url: string): Promise<void> {
    const c = new pg.Client({ connectionString: url, keepAlive: true });
    c.on('notification', (n) => {
      try {
        const t = JSON.parse(n.payload ?? '{}') as Record<string, string>;
        for (const kind of ['session', 'device', 'user']) if (t[kind]) this.io.in(`${kind}:${t[kind]}`).disconnectSockets(true);
      } catch { log('error', 'bad_kick'); }
    });
    c.on('error', () => {});
    c.on('end', () => {
      if (this.closed) return;
      // Revocations may have been missed: drop every socket. Phones reconnect and are checked again.
      log('error', 'listener_lost');
      this.io.disconnectSockets(true);
      const retry = () => { if (!this.closed) this.listen(url).catch(() => setTimeout(retry, 2000)); };
      setTimeout(retry, 1000);
    });
    try { await c.connect(); await c.query('LISTEN mehar_kick'); } catch (e) { c.removeAllListeners('end'); await c.end().catch(() => {}); throw e; }
    this.listener = c;
  }

  async close() {
    this.closed = true;
    for (const t of this.timers) clearTimeout(t);
    await this.io.close();
    await this.listener?.end().catch(() => {});
  }
}

/** nginx sits in front on the same machine and sets X-Real-IP; anything else is not trusted. */
export const clientIp = (s: Socket) => {
  const a = s.handshake.address;
  const local = a === '127.0.0.1' || a === '::1' || a === '::ffff:127.0.0.1';
  return (local && (s.handshake.headers['x-real-ip'] as string)) || a;
};
