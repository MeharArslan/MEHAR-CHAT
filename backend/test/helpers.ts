import { createCipheriv, createDecipheriv, createHash, randomBytes, randomUUID } from 'node:crypto';
import { mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import Olm from '@matrix-org/olm';
import pg from 'pg';
import { io, type Socket } from 'socket.io-client';
import { loadConfig, type Config } from '../src/config.js';
import { Db, migrate } from '../src/db.js';
import type { Push } from '../src/push.js';
import { startServer } from '../src/server.js';

process.env.LOG_SILENT ??= '1';
await Olm.init(); // test-only stand-in for the phone: Apache-2.0, same Olm protocol that vodozemac implements
export const PIN = '739154';
export const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
export async function until<T>(f: () => T | Promise<T>, ms = 4000): Promise<NonNullable<T>> {
  const end = Date.now() + ms;
  for (;;) { const v = await f(); if (v) return v as NonNullable<T>; if (Date.now() > end) throw new Error('timed out waiting'); await sleep(15); }
}

type Srv = Awaited<ReturnType<typeof startServer>>;
export interface World { cfg: Config; readonly srv: Srv; readonly url: string; readonly adminUrl: string; readonly db: Db; restart(): Promise<void>; close(): Promise<void>; user(phone: string, name: string): Promise<Phone>; pair(): Promise<{ a: Phone; b: Phone; c: string }> }
export async function boot(over: Record<string, unknown> = {}, push?: (db: Db) => Push): Promise<World> {
  const name = 't_' + randomBytes(6).toString('hex');
  const root = new pg.Client(process.env.TEST_PG + '/postgres');
  await root.connect(); await root.query(`CREATE DATABASE ${name}`); await root.end();
  const cfg = loadConfig({ DATABASE_URL: `${process.env.TEST_PG}/${name}`, DATA_DIR: await mkdtemp(join(tmpdir(), 'mehar-')), PORT: 0, ADMIN_PORT: 0, RATE_SCALE: 1000, PUSH_FALLBACK_MS: 300, ...over });
  const m = new Db(cfg.DATABASE_URL, 1); await migrate(m); await m.pool.end();
  let srv = await startServer(cfg, push);
  const w: World = {
    cfg, get srv() { return srv; }, get url() { return `http://127.0.0.1:${srv.port}`; }, get adminUrl() { return `http://127.0.0.1:${srv.adminPort}`; }, get db() { return srv.db; },
    async restart() { const { port } = srv; await srv.close(); srv = await startServer({ ...cfg, PORT: port }, push); },
    async close() { await srv.close(); },
    async user(phone: string, name: string): Promise<Phone> { const u = await srv.admin.createUser(phone, name, 'test'); const p = new Phone(w, phone); await p.activate(u.code); return p; },
    async pair(): Promise<{ a: Phone; b: Phone; c: string }> { const a = await w.user('+923001110001', 'Ali'), b = await w.user('+923001110002', 'Bilal'); const c = await a.openChat(b); return { a, b, c }; },
  };
  return w;
}


const enc = (s: string | Uint8Array) => Buffer.from(s as any).toString('base64');
const dec = (s: string) => Buffer.from(s, 'base64').toString();
export type Identity = { ed25519: string; curve25519: string; signature: string };
export const SIGN = { identity: 'mehar-chat/1/identity\n', key: 'mehar-chat/1/key\n' };
const verify = (ed: string, msg: string, sig: string) => { const u = new Olm.Utility(); try { u.ed25519_verify(ed, msg, sig); } finally { u.free(); } };
export const readIdentity = (data: string): Identity => { const i = JSON.parse(dec(data)); verify(i.ed25519, SIGN.identity + i.curve25519, i.signature); return i; };

/** A stand-in phone: real Olm keys and ratchets, real HTTP and real Socket.IO. */
export class Phone {
  userId = ''; deviceId = ''; deviceNumber = 0; deviceSecret = ''; token = ''; refresh = '';
  account = new Olm.Account(); ids!: { ed25519: string; curve25519: string };
  sessions = new Map<string, Olm.Session[]>(); peers = new Map<string, { userId: string; id: Identity }>();
  inbox: any[] = []; events: { type: string; d: any }[] = []; errors: string[] = []; cursor = 0; autoAck = true;
  sock?: Socket; private work: Promise<unknown> = Promise.resolve();
  constructor(private w: World, public phone: string) { this.account.create(); this.ids = JSON.parse(this.account.identity_keys()); }

  publicIdentity() { return enc(JSON.stringify({ ...this.ids, signature: this.account.sign(SIGN.identity + this.ids.curve25519) })); }
  makeKeys(n = 10) {
    const pub = (slot: string, [keyId, k]: [string, unknown]) => ({ slot, keyId, data: enc(JSON.stringify({ key: k, signature: this.account.sign(SIGN.key + k) })) });
    this.account.generate_one_time_keys(n); this.account.generate_fallback_key();
    const out = { reusable: Object.entries(JSON.parse(this.account.unpublished_fallback_key()).curve25519).map((e) => pub('fallback', e)), oneTime: Object.entries(JSON.parse(this.account.one_time_keys()).curve25519).map((e) => pub('one-time', e)) };
    this.account.mark_keys_as_published();
    return out;
  }
  async activateRaw(code: string, pin = PIN) {
    return this.call('POST', '/v1/auth/activate', { phone: this.phone, code, pin, device: { name: 'Test phone', suite: 'olm-v1', identity: this.publicIdentity(), keys: this.makeKeys() } });
  }
  async newPhone(password: string) {
    const r = await this.call('POST', '/v1/auth/login/new-phone', { phone: this.phone, password, device: { name: 'New phone', suite: 'olm-v1', identity: this.publicIdentity(), keys: this.makeKeys() } });
    if (r.status === 201) this.took(r);
    return r;
  }
  async activate(code: string, pin = PIN) {
    const r = await this.activateRaw(code, pin);
    if (r.status !== 201) throw new Error('activate ' + JSON.stringify(r.body));
    this.took(r);
  }
  private took(r: { body: any }) {
    Object.assign(this, { userId: r.body.userId, deviceId: r.body.deviceId, deviceNumber: r.body.deviceNumber, deviceSecret: r.body.deviceSecret, token: r.body.accessToken, refresh: r.body.refreshToken });
  }
  async call(method: string, path: string, body?: any, headers: Record<string, string> = {}): Promise<{ status: number; body: any; raw: Buffer }> {
    const raw = body instanceof Uint8Array;
    const r = await fetch(this.w.url + path, { method, headers: { ...(this.token ? { authorization: `Bearer ${this.token}` } : {}), ...(body && !raw ? { 'content-type': 'application/json' } : {}), ...headers }, body: body === undefined ? undefined : raw ? (body as any) : JSON.stringify(body) });
    const buf = Buffer.from(await r.arrayBuffer());
    let b: any = buf; try { b = JSON.parse(buf.toString()); } catch {}
    return { status: r.status, body: b, raw: buf };
  }
  async openChat(o: Phone) { return (await this.call('POST', '/v1/conversations', { userId: o.userId })).body.id as string; }

  async connect(front = true) {
    this.sock = io(this.w.url, { auth: { token: this.token, front }, transports: ['websocket'], reconnectionDelay: 100, reconnectionDelayMax: 300 });
    this.sock.on('receive_message', (m) => this.take([m]));
    this.sock.onAny((type, d) => { if (type !== 'receive_message') { this.events.push({ type, d }); if (d?.seq && type !== 'message_ack') this.cursor = Math.max(this.cursor, d.seq); } });
    await new Promise<void>((ok, bad) => { this.sock!.once('ready', () => ok()); this.sock!.once('connect_error', bad); });
  }
  offline() { this.sock?.disconnect(); this.sock = undefined; }
  emit(ev: string, d: any): Promise<any> { return this.sock!.timeout(4000).emitWithAck(ev, d); }
  got(type: string) { return this.events.filter((e) => e.type === type); }

  /** Decrypts strictly one at a time, skips what it already has, then confirms. */
  take(ms: any[]) {
    return (this.work = this.work.then(async () => {
      for (const m of ms) {
        if (this.inbox.some((x) => x.id === m.id)) continue;
        try {
          if (!this.peers.has(m.senderDeviceId)) await this.learn(m.senderId);
          const from = this.peers.get(m.senderDeviceId)!, body = dec(m.ciphertext), list = this.sessions.get(m.senderDeviceId) ?? [];
          let p: string | undefined;
          for (const x of list) { if (m.type === 0 && !x.matches_inbound(body)) continue; try { p = x.decrypt(m.type, body); list.splice(list.indexOf(x), 1); list.unshift(x); break; } catch {} }
          if (p === undefined) {
            if (m.type !== 0) throw new Error('no session fits');
            const x = new Olm.Session(); x.create_inbound_from(this.account, from.id.curve25519, body);
            p = x.decrypt(0, body); this.account.remove_one_time_keys(x); this.sessions.set(m.senderDeviceId, [x, ...list]);
          }
          this.inbox.push({ ...m, content: JSON.parse(p) });
        } catch (e) { this.errors.push((e as Error).name + ': ' + (e as Error).message); }
      }
      if (this.autoAck && ms.length) await this.call('POST', '/v1/receipts/delivered', { messageIds: ms.map((m) => m.id) });
    }));
  }
  async sync() {
    for (;;) {
      const s = (await this.call('GET', `/v1/sync?since=${this.cursor}`)).body;
      for (const e of s.events) this.events.push({ type: e.type, d: { seq: e.seq, ...e.payload } });
      this.cursor = s.cursor; await this.take(s.messages);
      if (!s.more || !this.autoAck) return s;
    }
  }
  /** Learns device identities without using up keys. */
  async learn(userId: string) { for (const d of (await this.call('GET', `/v1/users/${userId}/devices`)).body.devices) this.peers.set(d.deviceId, { userId, id: readIdentity(d.identity) }); }
  /** Starts sessions with every device of a user, checking each signature first. */
  async meet(userId: string) {
    const r = await this.call('GET', `/v1/users/${userId}/keys`);
    if (r.status !== 200) throw new Error('keys ' + JSON.stringify(r.body));
    for (const d of r.body.devices) {
      const id = readIdentity(d.identity), k = JSON.parse(dec((d.oneTime[0] ?? d.reusable[0]).data));
      verify(id.ed25519, SIGN.key + k.key, k.signature);
      const x = new Olm.Session(); x.create_outbound(this.account, id.curve25519, k.key);
      this.peers.set(d.deviceId, { userId, id }); this.sessions.set(d.deviceId, [x, ...(this.sessions.get(d.deviceId) ?? [])]);
    }
  }
  async seal(content: object) {
    const out = [];
    for (const deviceId of this.peers.keys()) {
      const x = this.sessions.get(deviceId)?.[0]; if (!x) continue;
      const c = x.encrypt(JSON.stringify(content)) as { type: number; body: string };
      out.push({ deviceId, type: c.type, ciphertext: enc(c.body) });
    }
    return out;
  }
  async build(chat: string, to: Phone, content: object, more: object = {}) {
    if (![...this.peers].some(([d, p]) => p.userId === to.userId && this.sessions.has(d))) await this.meet(to.userId);
    return { id: randomUUID(), conversationId: chat, envelopes: await this.seal(content), ...more };
  }
  async send(chat: string, to: Phone, text: string, more: object = {}) {
    const m = await this.build(chat, to, { text }, more);
    const r = this.sock ? await this.emit('send_message', m) : { ...(await this.call('POST', '/v1/messages', m)).body };
    return { ...m, r };
  }
}

/** The attachment scheme the Android app will use: fresh AES-256-GCM key per file, key travels in the message. */
export function sealFile(plain: Buffer) {
  const k = randomBytes(32), iv = randomBytes(12), c = createCipheriv('aes-256-gcm', k, iv);
  const blob = Buffer.concat([iv, c.update(plain), c.final(), c.getAuthTag()]);
  return { blob, key: k.toString('base64'), sha: createHash('sha256').update(blob).digest('base64') };
}
export function openFile(blob: Buffer, k: string) {
  const d = createDecipheriv('aes-256-gcm', Buffer.from(k, 'base64'), blob.subarray(0, 12));
  d.setAuthTag(blob.subarray(-16));
  return Buffer.concat([d.update(blob.subarray(12, -16)), d.final()]);
}
