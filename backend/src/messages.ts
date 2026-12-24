import { z } from 'zod';
import type { Principal } from './auth.js';
import { b64 } from './auth.js';
import type { Config } from './config.js';
import type { Db, Tx } from './db.js';
import { ApiError } from './util.js';

export const sendSchema = z.object({
  id: z.uuid(),
  conversationId: z.uuid(),
  kind: z.enum(['message', 'edit', 'reaction']).default('message'),
  targetId: z.uuid().optional(),
  attachmentIds: z.array(z.uuid()).max(30).default([]),
  envelopes: z.array(z.object({ deviceId: z.uuid(), type: z.number().int().min(0).max(255), ciphertext: b64(64 * 1024) })).max(10),
});
export const idsSchema = z.object({ messageIds: z.array(z.uuid()).min(1).max(200) });
export const readSchema = z.object({ conversationId: z.uuid(), upToSeq: z.number().int().min(1) });

export const NOT_BLOCKED = (a: string, b: string) =>
  `NOT EXISTS (SELECT 1 FROM blocked_users b WHERE (b.blocker_id = ${a} AND b.blocked_id = ${b}) OR (b.blocker_id = ${b} AND b.blocked_id = ${a}))`;

/** True when `viewer` may see something of user u whose setting is `level`. u.id and viewer are SQL expressions. */
export const MAY_SEE = (level: string, viewer: string) =>
  `(u.id = ${viewer} OR (${NOT_BLOCKED('u.id', viewer)} AND (${level} = 'everyone' OR (${level} = 'chats'
     AND EXISTS (SELECT 1 FROM conversations k WHERE k.user_a = least(u.id, ${viewer}) AND k.user_b = greatest(u.id, ${viewer}))))))`;

const envelopeSql = `SELECT m.id, m.conversation_id AS "conversationId", m.sender_id AS "senderId", sd.id AS "senderDeviceId", sd.device_number AS "senderDeviceNumber",
    m.seq, m.kind, m.target_id AS "targetId", m.created_at AS "createdAt", e.type, encode(e.ciphertext, 'base64') AS ciphertext, e.device_id AS "deviceId"
  FROM message_envelopes e JOIN messages m ON m.id = e.message_id JOIN devices sd ON sd.id = m.sender_device`;
const clean = ({ deviceId, ...m }: any) => ({ ...m, ciphertext: m.ciphertext.replace(/\n/g, '') });

export class Messages {
  /** Called after commit for each recipient device that got a new message. */
  onStored: (deviceIds: string[], messageId: string, kind: string) => void = () => {};
  constructor(private db: Db, private cfg: Config) {}

  /** The single authorization gate for conversation access. Not a member = looks the same as not existing. */
  async conversation(q: Pick<Db | Tx, 'one'>, id: string, userId: string, lock = false) {
    const c = await q.one(`SELECT id, user_a, user_b, last_seq FROM conversations WHERE id = $1 AND $2 IN (user_a, user_b)${lock ? ' FOR UPDATE' : ''}`, [id, userId]);
    if (!c) throw new ApiError(404, 'conversation_not_found');
    return { id: c.id as string, peerId: (c.user_a === userId ? c.user_b : c.user_a) as string, lastSeq: c.last_seq as number };
  }

  async open(p: Principal, peerId: string) {
    if (peerId === p.userId) throw new ApiError(400, 'cannot_chat_with_self');
    return this.db.tx(async (t) => {
      const peer = await t.one(`SELECT 1 FROM users u WHERE u.id = $1 AND u.status = 'active' AND ${NOT_BLOCKED('$1', '$2')}`, [peerId, p.userId]);
      const [a, b] = [p.userId, peerId].sort();
      let c = await t.one('SELECT id FROM conversations WHERE user_a = $1 AND user_b = $2', [a, b]);
      if (c) {
        const shown = await t.one('UPDATE conversation_members SET hidden = false WHERE conversation_id = $1 AND user_id = $2 AND hidden RETURNING 1', [c.id, p.userId]);
        if (shown) t.addEvent(p.userId, 'conversation_update', { conversationId: c.id, change: 'created' });
        return { id: c.id as string, created: false };
      }
      if (!peer) throw new ApiError(404, 'user_not_found');
      c = await t.one('INSERT INTO conversations (user_a, user_b) VALUES ($1,$2) ON CONFLICT DO NOTHING RETURNING id', [a, b]);
      if (!c) return { id: (await t.one('SELECT id FROM conversations WHERE user_a = $1 AND user_b = $2', [a, b])).id as string, created: false };
      await t.rows('INSERT INTO conversation_members (conversation_id, user_id) VALUES ($1,$2),($1,$3)', [c.id, a, b]);
      for (const u of [a!, b!]) t.addEvent(u, 'conversation_update', { conversationId: c.id, change: 'created' });
      return { id: c.id as string, created: true };
    });
  }

  async send(p: Principal, m: z.infer<typeof sendSchema>) {
    if ((m.kind === 'message') === !!m.targetId) throw new ApiError(400, 'bad_target');
    if (m.kind !== 'message' && m.attachmentIds.length) throw new ApiError(400, 'bad_attachments');
    return this.db.tx(async (t) => {
      const conv = await this.conversation(t, m.conversationId, p.userId, true); // serializes ordering inside the chat
      const old = await t.one('SELECT seq, created_at, sender_id, conversation_id FROM messages WHERE id = $1', [m.id]);
      if (old) {
        if (old.sender_id !== p.userId || old.conversation_id !== conv.id) throw new ApiError(409, 'id_conflict');
        return { id: m.id, seq: old.seq as number, createdAt: old.created_at as Date, duplicate: true };
      }
      const ok = await t.one(
        `SELECT EXISTS (SELECT 1 FROM blocked_users b WHERE b.blocker_id = $1 AND b.blocked_id = $2) AS withheld FROM users u WHERE u.id = $1 AND u.status = 'active'
           AND NOT EXISTS (SELECT 1 FROM blocked_users b WHERE b.blocker_id = $2 AND b.blocked_id = $1)`, [conv.peerId, p.userId]);
      if (!ok) throw new ApiError(403, 'recipient_unavailable');

      if (m.targetId) {
        const target = await t.one(
          `SELECT sender_id, deleted_at, created_at > now() - $3 * interval '1 minute' AS editable FROM messages WHERE id = $1 AND conversation_id = $2 AND kind = 'message'`,
          [m.targetId, conv.id, this.cfg.EDIT_WINDOW_MIN]);
        if (!target || target.deleted_at) throw new ApiError(404, 'target_not_found');
        if (m.kind === 'edit' && target.sender_id !== p.userId) throw new ApiError(403, 'not_your_message');
        if (m.kind === 'edit' && !target.editable) throw new ApiError(403, 'edit_window_closed');
      }

      // The phone must encrypt for exactly the devices that are active right now.
      const devices = await t.rows(
        `SELECT id, user_id FROM devices WHERE revoked_at IS NULL AND user_id = ANY($1::uuid[]) AND id <> $2 FOR SHARE`, [[conv.peerId, p.userId], p.deviceId]);
      const want = new Set(devices.map((d) => d.id)), got = new Set(m.envelopes.map((e) => e.deviceId));
      const missing = [...want].filter((d) => !got.has(d)), extra = [...got].filter((d) => !want.has(d));
      if (missing.length || extra.length || got.size !== m.envelopes.length) throw new ApiError(409, 'device_mismatch', { missing, extra });
      if (!devices.some((d) => d.user_id === conv.peerId)) throw new ApiError(403, 'recipient_unavailable');

      const { last_seq: seq } = await t.one('UPDATE conversations SET last_seq = last_seq + 1 WHERE id = $1 RETURNING last_seq', [conv.id]);
      const row = await t.one(
        `INSERT INTO messages (id, conversation_id, sender_id, sender_device, seq, kind, target_id, withheld) VALUES ($1,$2,$3,$4,$5,$6,$7,$8) RETURNING created_at`,
        [m.id, conv.id, p.userId, p.deviceId, seq, m.kind, m.targetId ?? null, ok.withheld]);
      // Blocked: the writer sees one tick and is not told. Nothing is kept for the person who blocked.
      const peers = new Set(devices.filter((d) => d.user_id === conv.peerId).map((d) => d.id as string));
      for (const e of m.envelopes) if (!ok.withheld || !peers.has(e.deviceId))
        await t.rows('INSERT INTO message_envelopes (message_id, device_id, type, ciphertext) VALUES ($1,$2,$3,$4)', [m.id, e.deviceId, e.type, e.ciphertext]);
      const files = [...new Set(m.attachmentIds)];
      if (files.length) {
        // You may only attach a file you uploaded or already received (forwarding).
        const n = await t.rows(
          `INSERT INTO message_attachments (message_id, attachment_id)
           SELECT $1, a.id FROM attachments a WHERE a.id = ANY($2::uuid[]) AND a.complete AND (a.owner_id = $3 OR EXISTS (
             SELECT 1 FROM message_attachments ma JOIN messages x ON x.id = ma.message_id JOIN conversations c ON c.id = x.conversation_id
             WHERE ma.attachment_id = a.id AND x.deleted_at IS NULL AND $3 IN (c.user_a, c.user_b))) RETURNING 1`, [m.id, files, p.userId]);
        if (n.length !== files.length) throw new ApiError(404, 'attachment_not_found');
      }
      if (m.kind === 'reaction' && !ok.withheld)
        await t.rows(`INSERT INTO message_reactions (message_id, user_id, reaction_message_id) VALUES ($1,$2,$3)
                      ON CONFLICT (message_id, user_id) DO UPDATE SET reaction_message_id = EXCLUDED.reaction_message_id`, [m.targetId, p.userId, m.id]);

      if (m.kind === 'message') await t.rows('UPDATE conversation_members SET hidden = false WHERE conversation_id = $1 AND hidden AND (user_id = $2 OR NOT $3)', [conv.id, p.userId, ok.withheld]);

      const live = await t.rows(`${envelopeSql} WHERE e.message_id = $1`, [m.id]);
      const peerDevices = ok.withheld ? [] : [...peers];
      t.after.push(() => {
        for (const e of live) this.db.emit({ room: `device:${e.deviceId}`, event: 'receive_message', data: clean(e) });
        this.onStored(peerDevices, m.id, m.kind);
      });
      return { id: m.id, seq: seq as number, createdAt: row.created_at as Date, duplicate: false };
    });
  }

  /** The phone has decrypted and saved these. Their ciphertext is erased here for good. */
  async delivered(p: Principal, ids: string[]) {
    await this.db.tx(async (t) => {
      const gone = await t.rows('DELETE FROM message_envelopes WHERE device_id = $1 AND message_id = ANY($2::uuid[]) RETURNING message_id', [p.deviceId, ids]);
      if (!gone.length) return;
      const fresh = await t.rows(
        `INSERT INTO message_receipts (message_id, user_id) SELECT id, $1 FROM messages WHERE id = ANY($2::uuid[]) AND sender_id <> $1 AND kind = 'message'
         ON CONFLICT DO NOTHING RETURNING message_id, delivered_at`, [p.userId, gone.map((g) => g.message_id)]);
      if (!fresh.length) return;
      const by = await t.rows(
        `SELECT conversation_id, sender_id, array_agg(id) AS ids FROM messages WHERE id = ANY($1::uuid[]) GROUP BY 1, 2`, [fresh.map((f) => f.message_id)]);
      for (const g of by) t.addEvent(g.sender_id, 'message_delivered', { conversationId: g.conversation_id, messageIds: g.ids, at: fresh[0].delivered_at });
    });
  }

  async read(p: Principal, conversationId: string, upToSeq: number) {
    await this.db.tx(async (t) => {
      const conv = await this.conversation(t, conversationId, p.userId);
      const upTo = Math.min(upToSeq, conv.lastSeq);
      const before = await t.one('SELECT last_read_seq, marked_unread FROM conversation_members WHERE conversation_id = $1 AND user_id = $2 FOR UPDATE', [conv.id, p.userId]);
      if (before.last_read_seq >= upTo && !before.marked_unread) return;
      await t.rows('UPDATE conversation_members SET last_read_seq = greatest(last_read_seq, $3), marked_unread = false WHERE conversation_id = $1 AND user_id = $2', [conv.id, p.userId, upTo]);
      t.addEvent(p.userId, 'conversation_update', { conversationId: conv.id, change: 'read', lastReadSeq: Math.max(upTo, before.last_read_seq) });
      const s = await t.one('SELECT bool_and(read_receipts) AS on FROM user_settings WHERE user_id IN ($1,$2)', [p.userId, conv.peerId]);
      if (!s.on) return; // privacy: nothing is recorded or sent
      const n = await t.rows(
        `INSERT INTO message_receipts AS r (message_id, user_id, read_at)
         SELECT id, $2, now() FROM messages WHERE conversation_id = $1 AND seq > $4 AND seq <= $3 AND sender_id <> $2 AND kind = 'message' AND deleted_at IS NULL AND NOT withheld
         ON CONFLICT (message_id, user_id) DO UPDATE SET read_at = now() WHERE r.read_at IS NULL
         RETURNING message_id, read_at`, [conv.id, p.userId, upTo, before.last_read_seq]);
      if (n.length) t.addEvent(conv.peerId, 'message_read', { conversationId: conv.id, messageIds: n.map((x) => x.message_id), at: n[0].read_at });
    });
  }

  /** Voice messages that this person has listened to. Follows the read-receipt switch of both. */
  async played(p: Principal, ids: string[]) {
    await this.db.tx(async (t) => {
      const n = await t.rows(
        `INSERT INTO message_receipts AS r (message_id, user_id, read_at, played_at)
         SELECT m.id, $1, now(), now() FROM messages m JOIN conversations c ON c.id = m.conversation_id
         WHERE m.id = ANY($2::uuid[]) AND $1 IN (c.user_a, c.user_b) AND m.sender_id <> $1 AND m.kind = 'message' AND m.deleted_at IS NULL AND NOT m.withheld
           AND (SELECT bool_and(read_receipts) FROM user_settings WHERE user_id IN (c.user_a, c.user_b))
         ON CONFLICT (message_id, user_id) DO UPDATE SET played_at = now(), read_at = coalesce(r.read_at, now()) WHERE r.played_at IS NULL
         RETURNING message_id, played_at`, [p.userId, ids]);
      if (!n.length) return;
      const by = await t.rows('SELECT conversation_id, sender_id, array_agg(id) AS ids FROM messages WHERE id = ANY($1::uuid[]) GROUP BY 1, 2', [n.map((x) => x.message_id)]);
      for (const g of by) t.addEvent(g.sender_id, 'message_played', { conversationId: g.conversation_id, messageIds: g.ids, at: n[0].played_at });
    });
  }

  async deleteForEveryone(p: Principal, id: string) {
    await this.db.tx(async (t) => {
      const m = await t.one(
        `SELECT conversation_id, deleted_at, withheld, created_at > now() - $3 * interval '1 minute' OR (SELECT special_privacy FROM users WHERE id = $2) AS ok FROM messages WHERE id = $1 AND sender_id = $2 AND kind = 'message' FOR UPDATE`,
        [id, p.userId, this.cfg.DELETE_WINDOW_MINUTES]);
      if (!m) throw new ApiError(404, 'message_not_found');
      if (m.deleted_at) return;
      if (!m.ok) throw new ApiError(403, 'delete_window_closed');
      const conv = await this.conversation(t, m.conversation_id, p.userId);
      await t.rows('UPDATE messages SET deleted_at = now() WHERE id = $1 OR target_id = $1', [id]);
      await t.rows('DELETE FROM message_envelopes WHERE message_id IN (SELECT id FROM messages WHERE id = $1 OR target_id = $1)', [id]);
      await t.rows('DELETE FROM message_attachments WHERE message_id IN (SELECT id FROM messages WHERE id = $1 OR target_id = $1)', [id]);
      for (const u of m.withheld ? [p.userId] : [p.userId, conv.peerId]) t.addEvent(u, 'message_deleted', { conversationId: conv.id, messageId: id });
    });
  }

  async list(p: Principal) {
    return this.db.rows(
      `SELECT c.id, c.last_seq AS "lastSeq", me.last_read_seq AS "lastReadSeq", me.cleared_seq AS "clearedSeq", me.pinned_at AS "pinnedAt", me.archived,
         me.muted_until AS "mutedUntil", me.marked_unread AS "markedUnread", me.hidden, u.id AS "peerId", u.display_name AS "peerName", u.status = 'deleted' AS "peerDeleted",
         CASE WHEN ${MAY_SEE('s.profile_visible', '$1::uuid')} THEN u.avatar_file END AS avatar,
         EXISTS (SELECT 1 FROM blocked_users b WHERE b.blocker_id = $1 AND b.blocked_id = u.id) AS blocked,
         (SELECT max(m.created_at) FROM messages m WHERE m.conversation_id = c.id AND m.seq = c.last_seq) AS "lastMessageAt",
         (SELECT count(*)::int FROM messages m WHERE m.conversation_id = c.id AND m.seq > greatest(me.last_read_seq, me.cleared_seq)
            AND m.sender_id <> $1 AND m.kind = 'message' AND m.deleted_at IS NULL AND NOT m.withheld) AS unread
       FROM conversation_members me JOIN conversations c ON c.id = me.conversation_id
       JOIN users u ON u.id = CASE WHEN c.user_a = $1 THEN c.user_b ELSE c.user_a END LEFT JOIN user_settings s ON s.user_id = u.id
       WHERE me.user_id = $1 ORDER BY me.pinned_at DESC NULLS LAST, "lastMessageAt" DESC NULLS LAST`, [p.userId]);
  }

  /** When my message arrived and was read. Read times exist only while both people allow read receipts. */
  async info(p: Principal, id: string) {
    const r = await this.db.one(
      `SELECT m.created_at AS "sentAt", r.delivered_at AS "deliveredAt", r.read_at AS "readAt", r.played_at AS "playedAt" FROM messages m LEFT JOIN message_receipts r ON r.message_id = m.id
       WHERE m.id = $1 AND m.sender_id = $2 AND m.kind = 'message'`, [id, p.userId]);
    if (!r) throw new ApiError(404, 'message_not_found');
    return r;
  }

  /** Metadata history. The readable text lives only in the phone's own database. */
  async history(p: Principal, conversationId: string, beforeSeq: number, limit: number) {
    await this.conversation(this.db, conversationId, p.userId);
    return this.db.rows(
      `SELECT m.id, m.seq, m.sender_id AS "senderId", m.kind, m.target_id AS "targetId", m.created_at AS "createdAt", m.deleted_at AS "deletedAt",
         r.delivered_at AS "deliveredAt", r.read_at AS "readAt", r.played_at AS "playedAt"
       FROM messages m LEFT JOIN message_receipts r ON r.message_id = m.id
       WHERE m.conversation_id = $1 AND m.seq < $2 AND (m.sender_id = $3 OR NOT m.withheld) AND m.seq > (SELECT cleared_seq FROM conversation_members WHERE conversation_id = $1 AND user_id = $3)
       ORDER BY m.seq DESC LIMIT $4`, [conversationId, beforeSeq, p.userId, limit]);
  }

  async updateMember(p: Principal, conversationId: string, c: { pinned?: boolean; archived?: boolean; mutedUntil?: Date | null; clear?: boolean; unread?: boolean; remove?: boolean }) {
    await this.db.tx(async (t) => {
      const conv = await this.conversation(t, conversationId, p.userId);
      const r = await t.one(
        `UPDATE conversation_members SET
           pinned_at = CASE WHEN $3::boolean IS NULL THEN pinned_at WHEN $3 THEN coalesce(pinned_at, now()) END,
           archived = coalesce($4, archived),
           muted_until = CASE WHEN $5 THEN $6 ELSE muted_until END,
           cleared_seq = CASE WHEN $7 THEN $8 ELSE cleared_seq END,
           marked_unread = coalesce($9, marked_unread), hidden = hidden OR $10
         WHERE conversation_id = $1 AND user_id = $2
         RETURNING pinned_at AS "pinnedAt", archived, muted_until AS "mutedUntil", cleared_seq AS "clearedSeq", marked_unread AS "markedUnread", hidden`,
        [conv.id, p.userId, c.remove ? false : c.pinned ?? null, c.remove ? false : c.archived ?? null, c.mutedUntil !== undefined, c.mutedUntil ?? null, !!(c.clear || c.remove), conv.lastSeq, c.remove ? false : c.unread ?? null, !!c.remove]);
      t.addEvent(p.userId, 'conversation_update', { conversationId: conv.id, change: 'settings', ...r });
    });
  }

  /** Reconnect catch-up: missed events in order, then ciphertext still waiting for this device. */
  async sync(p: Principal, since: number) {
    const u = await this.db.one('SELECT event_seq FROM users WHERE id = $1', [p.userId]);
    const events = await this.db.rows('SELECT seq, type, payload FROM user_events WHERE user_id = $1 AND seq > $2 ORDER BY seq LIMIT 500', [p.userId, since]);
    // Old events were pruned: the phone must reload its conversation list and receipts instead of trusting a gap.
    const reset = since > u.event_seq || (since < u.event_seq && events[0]?.seq !== since + 1);
    const messages = await this.db.rows(`${envelopeSql} WHERE e.device_id = $1 ORDER BY e.created_at, m.seq LIMIT 200`, [p.deviceId]);
    return { reset, cursor: reset ? u.event_seq : (events.at(-1)?.seq ?? since), more: (!reset && events.length === 500) || messages.length === 200,
      events: reset ? [] : events, messages: messages.map(clean) };
  }
}
