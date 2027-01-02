import { randomBytes, randomUUID } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { readdir } from 'node:fs/promises';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { boot, openFile, Phone, sealFile, sleep, until, type World } from './helpers.js';

let w: World, a: Phone, b: Phone, c: string;
beforeEach(async () => { w = await boot(); ({ a, b, c } = await w.pair()); });
afterEach(async () => { a.offline(); b.offline(); await w.close(); });

describe('end-to-end encryption', () => {
  it('decrypts on the other phone, both ways, and the server never holds the text', async () => {
    await a.connect(); await b.connect();
    b.autoAck = false; // keep ciphertext in the database so it can be inspected
    const secret = 'Khufia-baat-' + randomBytes(6).toString('hex');
    await a.send(c, b, secret);
    const m = await until(() => b.inbox[0]);
    expect(m.content.text).toBe(secret);
    expect(m.type).toBe(0);
    const dump = execFileSync('pg_dump', ['--inserts', w.cfg.DATABASE_URL]).toString();
    expect(dump).toContain(m.id);
    expect(dump).not.toContain(secret);
    expect(dump).not.toContain(Buffer.from(secret).toString('hex'));
    await b.send(c, a, 'jawab');
    expect((await until(() => a.inbox[0])).content.text).toBe('jawab');
    await a.send(c, b, 'dusra');
    expect((await until(() => b.inbox[1])).type).toBe(1); // ratchet session established
    expect([...a.errors, ...b.errors]).toEqual([]);
  });
  it('stores no private key and rejects tampered ciphertext', async () => {
    const dump = execFileSync('pg_dump', ['--inserts', w.cfg.DATABASE_URL]).toString();
    expect(Object.keys((await w.db.one('SELECT * FROM encryption_identity_keys LIMIT 1'))!)).toEqual(['device_id', 'data']);
    for (const p of [a, b]) expect(dump).not.toContain(p.account.pickle('')); // pickle = the phone's private state
    const m = await a.build(c, b, { text: 'x' });
    const raw = Buffer.from(m.envelopes[0]!.ciphertext, 'base64'); raw[raw.length - 20] = raw[raw.length - 20] === 65 ? 66 : 65;
    m.envelopes[0]!.ciphertext = raw.toString('base64');
    expect((await a.call('POST', '/v1/messages', m)).status).toBe(201);
    await b.sync();
    expect(b.inbox).toEqual([]); expect(b.errors.length).toBe(1);
  });
  it('a server that swaps a key is caught by the phone', async () => {
    const x = new Phone(w, 'attacker'), forged = x.makeKeys(1);
    await w.db.rows('UPDATE encryption_pre_keys SET data = $2 WHERE device_id = $1', [b.deviceId, Buffer.from(forged.oneTime[0]!.data, 'base64')]);
    await expect(a.meet(b.userId)).rejects.toThrow();
    const id = JSON.parse(Buffer.from(b.publicIdentity(), 'base64').toString()); id.curve25519 = x.ids.curve25519;
    await w.db.rows('UPDATE encryption_identity_keys SET data = $2 WHERE device_id = $1', [b.deviceId, Buffer.from(JSON.stringify(id))]);
    await expect(a.meet(b.userId)).rejects.toThrow();
  });
  it('gives each one-time key once, and still works when they run out', async () => {
    const x = await w.user('+923001110003', 'Chand'); await x.openChat(b);
    const seen = new Set<string>();
    const both = await Promise.all(Array.from({ length: 12 }, (_, i) => (i % 2 ? a : x).call('GET', `/v1/users/${b.userId}/keys`)));
    let none = 0;
    for (const r of both) { const k = r.body.devices[0].oneTime[0]; if (!k) none++; else { expect(seen.has(k.keyId)).toBe(false); seen.add(k.keyId); } }
    expect([seen.size, none]).toEqual([10, 2]);
    await a.send(c, b, 'bina one-time key'); await b.sync();
    expect(b.inbox[0].content.text).toBe('bina one-time key');
  });
  it('reinstall: new keys work, old phone is cut off, sender is told to re-encrypt', async () => {
    await a.connect(); await b.connect();
    await a.send(c, b, 'pehla'); await until(() => b.inbox.length === 1);
    const { code } = await w.srv.admin.issueCode(b.userId, 'recovery', 'test');
    const b2 = new Phone(w, b.phone); await b2.activate(code, '846205');
    await until(() => !b.sock!.connected);
    expect((await b.call('GET', '/v1/me')).status).toBe(401);
    await until(() => a.got('devices_changed').some((e) => e.d.userId === b.userId));
    const bad = await a.send(c, b, 'purani key');
    expect(bad.r).toMatchObject({ ok: false, error: 'device_mismatch', missing: [b2.deviceId], extra: [b.deviceId] });
    a.peers.clear(); a.sessions.clear(); await a.meet(b.userId);
    await a.send(c, b2, 'nayi key'); await b2.sync();
    expect(b2.inbox.map((m) => m.content.text)).toEqual(['nayi key']);
  });
  it('linked device: every device of both people can read, and the PIN is needed to link', async () => {
    const { code } = await w.srv.admin.issueCode(b.userId, 'new_device', 'test');
    const b2 = new Phone(w, b.phone);
    expect((await b2.activateRaw(code, '000111')).status).toBe(401);
    await b2.activate(code);
    await a.send(c, b, 'dono ko'); await b.sync(); await b2.sync();
    expect([b.inbox[0].content.text, b2.inbox[0].content.text]).toEqual(['dono ko', 'dono ko']);
    await b.meet(b.userId); await b.meet(a.userId);
    await b.send(c, a, 'apni copy'); await b2.sync(); await a.sync();
    expect(b2.inbox[1].content.text).toBe('apni copy'); expect(a.inbox[0].content.text).toBe('apni copy');
  });
});

describe('ticks, presence and typing', () => {
  it('SENT -> DELIVERED -> READ come only from real confirmations', async () => {
    await a.connect(); await b.connect(); b.autoAck = false;
    const m = await a.send(c, b, 'salam');
    expect(m.r).toMatchObject({ ok: true, seq: 1, duplicate: false });
    await until(() => b.inbox[0]); await sleep(150);
    expect(a.got('message_delivered')).toEqual([]);
    await b.emit('message_delivered', { messageIds: [m.id] });
    expect((await until(() => a.got('message_delivered')[0])).d.messageIds).toEqual([m.id]);
    expect(a.got('message_read')).toEqual([]);
    expect((await b.call('GET', '/v1/conversations')).body.conversations[0].unread).toBe(1);
    await b.emit('message_read', { conversationId: c, upToSeq: 1 });
    expect((await until(() => a.got('message_read')[0])).d.messageIds).toEqual([m.id]);
    expect((await b.call('GET', '/v1/conversations')).body.conversations[0].unread).toBe(0);
    expect((await w.db.one('SELECT count(*)::int n FROM message_envelopes')).n).toBe(0); // ciphertext erased
  });
  it('read receipts off: no blue tick is sent or stored', async () => {
    await b.call('PATCH', '/v1/me', { readReceipts: false });
    await a.connect(); await a.send(c, b, 'x'); await b.sync();
    await b.call('POST', '/v1/receipts/read', { conversationId: c, upToSeq: 1 }); await sleep(150);
    expect(a.got('message_delivered').length).toBe(1); expect(a.got('message_read')).toEqual([]);
    expect((await w.db.one('SELECT read_at FROM message_receipts')).read_at).toBeNull();
  });
  it('a voice message is marked as played, only by the listener and only with read receipts on', async () => {
    const m = (await a.send(c, b, 'voice')).r; await b.sync(); await a.call('POST', '/v1/receipts/played', { messageIds: [m.id] }); await a.sync(); expect(a.got('message_played')).toEqual([]);
    for (const _ of [1, 2]) expect((await b.call('POST', '/v1/receipts/played', { messageIds: [m.id] })).status).toBe(204);
    await a.sync(); expect(a.got('message_played').length).toBe(1); expect((await a.call('GET', `/v1/messages/${m.id}/info`)).body.playedAt).toBeTruthy();
    const n = (await a.send(c, b, 'voice 2')).r; await b.sync(); await b.call('PATCH', '/v1/me', { readReceipts: false });
    await b.call('POST', '/v1/receipts/played', { messageIds: [n.id] }); await a.sync(); expect(a.got('message_played').length).toBe(1);
  });
  it('typing, online and last seen are live, and respect privacy and blocking', async () => {
    await a.connect(); await b.connect();
    await until(() => a.got('user_online').some((e) => e.d.userId === b.userId));
    await b.emit('typing_start', { conversationId: c }); await b.emit('typing_stop', { conversationId: c });
    await until(() => a.got('typing_start').length && a.got('typing_stop').length);
    await b.emit('typing_start', { conversationId: c, what: 'audio' }); await until(() => a.got('typing_start').length === 2); expect(a.got('typing_start').map((e) => e.d.what)).toEqual(['text', 'audio']);
    b.offline();
    expect((await until(() => a.got('user_offline')[0])).d.lastSeenAt).toBeTruthy();
    await b.call('PATCH', '/v1/me', { lastSeenVisible: 'nobody' });
    await b.connect(); await sleep(150);
    expect(a.got('user_online').length).toBe(1);
    expect((await a.emit('presence', { userId: b.userId })).presence).toMatchObject({ online: null, lastSeenAt: null });
    await b.call('PUT', `/v1/blocks/${a.userId}`); a.events = [];
    await b.emit('typing_start', { conversationId: c }); await sleep(100);
    expect(a.got('typing_start')).toEqual([]);
  });
});

describe('offline, retry and order', () => {
  it('retrying the same message never duplicates it, even in parallel', async () => {
    const m = await a.build(c, b, { text: 'ek hi dafa' });
    const rs = await Promise.all(Array.from({ length: 8 }, () => a.call('POST', '/v1/messages', m)));
    expect(rs.filter((r) => r.status === 201).length).toBe(1);
    expect(new Set(rs.map((r) => r.body.seq)).size).toBe(1);
    await b.sync(); await b.sync(); expect(b.inbox.length).toBe(1);
  });
  it('messages wait for an offline phone and arrive in order after reconnect', async () => {
    for (let i = 0; i < 25; i++) await a.send(c, b, `m${i}`);
    await b.connect(); await b.sync();
    expect(b.inbox.map((m) => m.content.text)).toEqual(Array.from({ length: 25 }, (_, i) => `m${i}`));
    expect(b.inbox.map((m) => m.seq)).toEqual(Array.from({ length: 25 }, (_, i) => i + 1));
  });
  it('both writing at once: one gapless order, nothing lost, no change-feed gaps', async () => {
    const msgs: [Phone, any][] = [];
    for (let i = 0; i < 20; i++) { msgs.push([a, await a.build(c, b, { text: `a${i}` })]); msgs.push([b, await b.build(c, a, { text: `b${i}` })]); }
    const rs = await Promise.all(msgs.map(([p, m]) => p.call('POST', '/v1/messages', m)));
    expect(rs.map((r) => r.body.seq).sort((x, y) => x - y)).toEqual(Array.from({ length: 40 }, (_, i) => i + 1));
    await Promise.all([a.sync(), b.sync()]); await a.sync(); await b.sync();
    expect([a.inbox.length, b.inbox.length, a.errors, b.errors]).toEqual([20, 20, [], []]);
    const seqs = (await w.db.rows('SELECT seq FROM user_events WHERE user_id = $1 ORDER BY seq', [a.userId])).map((r) => r.seq);
    expect(seqs).toEqual(seqs.map((_, i) => i + 1));
    expect(a.got('message_delivered').flatMap((e) => e.d.messageIds).length).toBe(20);
  });
  it('server restart: phones reconnect by themselves, pending messages survive', async () => {
    await a.connect(); await b.connect(); b.autoAck = false;
    await a.send(c, b, 'restart se pehle'); await until(() => b.inbox.length === 1);
    b.inbox = []; b.sessions.clear(); // phone lost the unsaved message
    await w.restart();
    await until(() => a.sock!.connected && b.sock!.connected, 8000);
    expect((await b.call('GET', '/v1/sync?since=0')).body.messages.length).toBe(1);
    b.autoAck = true;
  });
  it('a phone that was away too long is told to reload instead of missing events', async () => {
    for (let i = 0; i < 3; i++) await a.send(c, b, 'x'); await b.sync();
    await w.db.rows('DELETE FROM user_events WHERE user_id = $1 AND seq <= 2', [a.userId]);
    expect((await a.call('GET', '/v1/sync?since=0')).body.reset).toBe(true);
    expect((await a.call('GET', '/v1/sync?since=2')).body.reset).toBe(false);
  });
});

describe('message actions', () => {
  it('edit, reaction, reply content and delete for everyone', async () => {
    await a.connect(); await b.connect();
    const m = await a.send(c, b, 'galat'); await until(() => b.inbox.length === 1);
    expect((await a.send(c, b, 'sahi', { kind: 'edit', targetId: m.id })).r.ok).toBe(true);
    expect((await until(() => b.inbox[1]))).toMatchObject({ kind: 'edit', targetId: m.id, content: { text: 'sahi' } });
    expect((await b.send(c, a, '👍', { kind: 'reaction', targetId: m.id })).r.ok).toBe(true);
    expect((await until(() => a.inbox[0]))).toMatchObject({ kind: 'reaction', targetId: m.id });
    expect((await b.send(c, a, 'hack', { kind: 'edit', targetId: m.id })).r.error).toBe('not_your_message');
    expect((await b.call('DELETE', `/v1/messages/${m.id}`)).status).toBe(404);
    expect((await a.call('DELETE', `/v1/messages/${m.id}`)).status).toBe(204);
    await until(() => b.got('message_deleted').length && a.got('message_deleted').length);
    expect((await a.send(c, b, 'late', { kind: 'edit', targetId: m.id })).r.error).toBe('target_not_found');
  });
  it('deleting before delivery means the other phone never gets the text', async () => {
    const m = await a.send(c, b, 'wapis'); await a.call('DELETE', `/v1/messages/${m.id}`);
    await b.sync(); expect(b.inbox).toEqual([]); expect(b.got('message_deleted').length).toBe(1);
  });
  it('edit and delete windows close', async () => {
    const m = await a.send(c, b, 'x');
    await w.db.rows(`UPDATE messages SET created_at = now() - interval '5 days'`);
    expect((await a.call('POST', '/v1/messages', await a.build(c, b, {}, { kind: 'edit', targetId: m.id }))).body.error).toBe('edit_window_closed');
    expect((await a.call('DELETE', `/v1/messages/${m.id}`)).body.error).toBe('delete_window_closed');
    const at = (min: number) => w.db.rows(`UPDATE messages SET created_at = now() - $1 * interval '1 minute'`, [min]);
    await at(31); expect((await a.call('DELETE', `/v1/messages/${m.id}`)).body.error).toBe('delete_window_closed');
    // The owner's account has no limit, but only for its own messages.
    await w.db.rows('UPDATE users SET special_privacy = true WHERE id = $1', [b.userId]); expect((await b.call('DELETE', `/v1/messages/${m.id}`)).status).toBe(404);
    await w.db.rows('UPDATE users SET special_privacy = true WHERE id = $1', [a.userId]); await at(9999); expect((await a.call('DELETE', `/v1/messages/${m.id}`)).status).toBe(204);
    const n = await a.send(c, b, 'y'); await w.db.rows('UPDATE users SET special_privacy = false'); await at(29); expect((await a.call('DELETE', `/v1/messages/${n.id}`)).status).toBe(204);
  });
  it('pin, mute, archive, clear, unread and paging belong to one person only', async () => {
    for (let i = 0; i < 7; i++) await a.send(c, b, `${i}`);
    const p1 = (await b.call('GET', `/v1/conversations/${c}/messages?limit=3`)).body.messages;
    const p2 = (await b.call('GET', `/v1/conversations/${c}/messages?limit=3&before=${p1.at(-1).seq}`)).body.messages;
    expect([...p1, ...p2].map((m: any) => m.seq)).toEqual([7, 6, 5, 4, 3, 2]);
    expect((await b.call('GET', '/v1/conversations')).body.conversations[0].unread).toBe(7);
    await b.call('PATCH', `/v1/conversations/${c}`, { pinned: true, archived: true, mutedUntil: '2030-01-01T00:00:00Z', clear: true });
    expect((await b.call('GET', '/v1/conversations')).body.conversations[0]).toMatchObject({ archived: true, unread: 0, clearedSeq: 7, pinnedAt: expect.any(String), mutedUntil: '2030-01-01T00:00:00.000Z' });
    expect((await a.call('GET', '/v1/conversations')).body.conversations[0]).toMatchObject({ archived: false, clearedSeq: 0, pinnedAt: null });
    expect((await b.call('GET', `/v1/conversations/${c}/messages`)).body.messages).toEqual([]);
  });
});

describe('encrypted attachments', () => {
  const start = async (p: Phone, f: ReturnType<typeof sealFile>) => (await p.call('POST', '/v1/attachments', { size: f.blob.length, sha256: f.sha })).body.id as string;
  it('resumes a broken upload, decrypts on the other phone, stays private, and can be forwarded', async () => {
    const plain = Buffer.concat([Buffer.from('%PDF-secret'), randomBytes(700_000)]), f = sealFile(plain), id = await start(a, f);
    await a.call('PATCH', `/v1/attachments/${id}`, f.blob.subarray(0, 300_000), { 'upload-offset': '0' });
    expect((await a.call('GET', `/v1/attachments/${id}/status`)).body).toMatchObject({ offset: 300_000, complete: false });
    expect((await a.call('PATCH', `/v1/attachments/${id}`, f.blob.subarray(0, 10), { 'upload-offset': '0' })).body).toMatchObject({ error: 'wrong_offset', offset: 300_000 });
    expect((await a.send(c, b, 'x', { attachmentIds: [id] })).r.error).toBe('attachment_not_found'); // not finished yet
    expect((await a.call('PATCH', `/v1/attachments/${id}`, f.blob.subarray(300_000), { 'upload-offset': '300000' })).body.complete).toBe(true);
    expect((await b.call('GET', `/v1/attachments/${id}`)).status).toBe(404); // not shared yet
    const m = await a.build(c, b, { file: { id, key: f.key, name: 'raaz.pdf' } }, { attachmentIds: [id] });
    expect((await a.call('POST', '/v1/messages', m)).status).toBe(201);
    await b.sync();
    const got = await b.call('GET', `/v1/attachments/${id}`);
    expect(got.raw.includes(Buffer.from('%PDF-secret'))).toBe(false);
    expect(openFile(got.raw, b.inbox[0].content.file.key).equals(plain)).toBe(true);
    expect((await b.call('GET', `/v1/attachments/${id}`, undefined, { range: 'bytes=100-199' })).raw.equals(f.blob.subarray(100, 200))).toBe(true);
    const x = await w.user('+923001110003', 'Chand');
    expect((await x.call('GET', `/v1/attachments/${id}`)).status).toBe(404);
    expect((await x.call('GET', `/v1/attachments/${id}/status`)).status).toBe(404);
    const steal = await x.openChat(a);
    expect((await x.send(steal, a, 'churaya', { attachmentIds: [id] })).r.error).toBe('attachment_not_found');
    const c2 = await b.openChat(x), fwd = await b.build(c2, x, { file: b.inbox[0].content.file }, { attachmentIds: [id] });
    fwd.envelopes = fwd.envelopes.filter((e) => e.deviceId === x.deviceId);
    expect((await b.call('POST', '/v1/messages', fwd)).status).toBe(201);
    await x.sync();
    expect(openFile((await x.call('GET', `/v1/attachments/${id}`)).raw, x.inbox[0].content.file.key).equals(plain)).toBe(true);
    await a.call('DELETE', `/v1/messages/${m.id}`);
    expect((await x.call('GET', `/v1/attachments/${id}`)).status).toBe(200); // the forward still stands
  });
  it('rejects wrong content, oversize files and overruns', async () => {
    const f = sealFile(randomBytes(1000)), id = await start(a, f);
    expect((await a.call('PATCH', `/v1/attachments/${id}`, randomBytes(f.blob.length), { 'upload-offset': '0' })).body.error).toBe('hash_mismatch');
    expect((await a.call('PATCH', `/v1/attachments/${id}`, randomBytes(f.blob.length + 1), { 'upload-offset': '0' })).status).toBe(413);
    expect((await a.call('GET', `/v1/attachments/${id}/status`)).body.offset).toBe(0);
    expect((await a.call('POST', '/v1/attachments', { size: 101 * 1048576, sha256: f.sha })).status).toBe(413);
  });
  it('retention removes old files from disk', async () => {
    const f = sealFile(randomBytes(500)), id = await start(a, f);
    await a.call('PATCH', `/v1/attachments/${id}`, f.blob, { 'upload-offset': '0' });
    expect(await readdir(w.cfg.DATA_DIR + '/files')).toEqual([id]);
    await w.db.rows(`UPDATE attachments SET created_at = now() - interval '40 days'`);
    const { cleanup } = await import('../src/maintenance.js');
    await cleanup(w.db, w.srv.files, w.cfg);
    expect(await readdir(w.cfg.DATA_DIR + '/files')).toEqual([]);
  });
});

describe('one-to-one only', () => {
  it('the database itself refuses a third member', async () => {
    const x = await w.user('+923001110003', 'Chand');
    await expect(w.db.rows('INSERT INTO conversation_members (conversation_id, user_id) VALUES ($1,$2)', [c, x.userId])).rejects.toThrow(/group conversations/);
    await expect(w.db.rows('UPDATE conversations SET user_b = $2 WHERE id = $1', [c, x.userId])).rejects.toThrow();
    expect((await a.call('POST', '/v1/conversations', { userId: b.userId, members: [x.userId] })).status).toBe(400);
    expect((await a.call('POST', '/v1/conversations', { userId: a.userId })).status).toBe(400);
    const both = await Promise.all([a.openChat(x), x.openChat(a), a.openChat(x), x.openChat(a)]);
    expect(new Set(both).size).toBe(1);
  });
});

describe('call signaling', () => {
  it('invite rings the peer and hands both sides ICE servers; SDP/ICE relay, accept and end reach the other side', async () => {
    await a.connect(); await b.connect();
    const callId = randomUUID();
    // a invites b
    const invite = await a.emit('call_invite', { conversationId: c, callId, media: 'audio' });
    expect(invite.ok).toBe(true);
    expect(Array.isArray(invite.ice)).toBe(true);
    expect(invite.ice[0].urls.length).toBeGreaterThan(0); // STUN at least
    const incoming = (await until(() => b.got('call_incoming')[0]))!.d;
    expect(incoming).toMatchObject({ callId, conversationId: c, fromUserId: a.userId, media: 'audio' });
    // a relays an SDP offer, b relays an ICE candidate back
    await a.emit('call_signal', { conversationId: c, callId, data: { type: 'offer', sdp: 'v=0...' } });
    const offer = (await until(() => b.got('call_signal')[0]))!.d;
    expect(offer).toMatchObject({ callId, fromUserId: a.userId });
    expect(offer.data.type).toBe('offer');
    await b.emit('call_signal', { conversationId: c, callId, data: { type: 'candidate', mid: '0', line: 0, sdp: 'candidate:...' } });
    expect((await until(() => a.got('call_signal')[0]))!.d.data.type).toBe('candidate');
    // b accepts -> a is told, b also receives ICE
    const accept = await b.emit('call_accept', { conversationId: c, callId });
    expect(Array.isArray(accept.ice)).toBe(true);
    expect((await until(() => a.got('call_accepted')[0]))!.d).toMatchObject({ callId, fromUserId: b.userId });
    // a ends -> b is told
    await a.emit('call_end', { conversationId: c, callId });
    expect((await until(() => b.got('call_ended')[0]))!.d).toMatchObject({ callId, fromUserId: a.userId, event: 'call_end' });
  });

  it('refuses to ring across a block and on an unknown conversation', async () => {
    await a.connect(); await b.connect();
    await b.call('PUT', `/v1/blocks/${a.userId}`);
    expect((await a.emit('call_invite', { conversationId: c, callId: randomUUID(), media: 'audio' })).error).toBe('blocked');
    expect((await a.emit('call_invite', { conversationId: randomUUID(), callId: randomUUID(), media: 'video' })).error).toBe('conversation_not_found');
  });
});
