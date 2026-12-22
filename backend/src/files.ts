import { createHash } from 'node:crypto';
import { createReadStream, createWriteStream } from 'node:fs';
import { mkdir, rename, rm, stat, truncate } from 'node:fs/promises';
import type { IncomingMessage } from 'node:http';
import { join } from 'node:path';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import type { Principal } from './auth.js';
import type { Config } from './config.js';
import type { Db } from './db.js';
import { ApiError, sameBytes } from './util.js';

const limiter = (max: number) => {
  let n = 0;
  return new Transform({ transform(c, _e, cb) { n += c.length; n > max ? cb(new ApiError(413, 'too_large')) : cb(null, c); } });
};

/** Resumable storage for files the phone has already encrypted. The server never sees a key, name or type. */
export class Files {
  private busy = new Set<string>();
  constructor(private db: Db, private cfg: Config) {}
  path(rel: string) { return join(this.cfg.DATA_DIR, rel); }
  async init() { for (const d of ['files', 'partial', 'avatars', 'public']) await mkdir(this.path(d), { recursive: true, mode: 0o700 }); }
  async remove(rels: string[]) { for (const r of rels) await rm(this.path(r), { force: true }); }

  async create(p: Principal, size: number, sha: Buffer) {
    if (size > this.cfg.MAX_FILE_MB * 1048576) throw new ApiError(413, 'too_large');
    return this.db.tx(async (t) => {
      await t.rows('SELECT pg_advisory_xact_lock(727002)');
      const s = await t.one('SELECT coalesce(sum(size), 0)::bigint AS total FROM attachments');
      if (s.total + size > this.cfg.MAX_STORAGE_GB * 1073741824) throw new ApiError(507, 'storage_full');
      return t.one('INSERT INTO attachments (owner_id, size, sha256) VALUES ($1,$2,$3) RETURNING id', [p.userId, size, sha]);
    });
  }

  private async own(p: Principal, id: string) {
    const a = await this.db.one('SELECT id, size, sha256, complete FROM attachments WHERE id = $1 AND owner_id = $2', [id, p.userId]);
    if (!a) throw new ApiError(404, 'attachment_not_found');
    return a;
  }
  private offset(id: string) { return stat(this.path(`partial/${id}`)).then((s) => s.size, () => 0); }
  async status(p: Principal, id: string) {
    const a = await this.own(p, id);
    return { id, size: a.size, complete: a.complete, offset: a.complete ? a.size : await this.offset(id) };
  }

  /** Appends from `offset`. If the network drops, the phone asks for status and continues from there. */
  async append(p: Principal, id: string, offset: number, body: IncomingMessage) {
    const a = await this.own(p, id);
    if (a.complete) return { offset: a.size, complete: true };
    if (this.busy.has(id)) throw new ApiError(409, 'upload_in_progress');
    this.busy.add(id);
    const tmp = this.path(`partial/${id}`);
    try {
      const have = await this.offset(id);
      if (offset !== have) throw new ApiError(409, 'wrong_offset', { offset: have });
      try { await pipeline(body, limiter(a.size - have), createWriteStream(tmp, { flags: 'a', mode: 0o600 })); }
      catch (e) {
        if (e instanceof ApiError) await truncate(tmp, have).catch(() => {});
        throw e instanceof ApiError ? e : new ApiError(400, 'upload_interrupted');
      }
      const now = await this.offset(id);
      if (now < a.size) return { offset: now, complete: false };
      const h = createHash('sha256');
      await pipeline(createReadStream(tmp), h);
      if (!sameBytes(h.digest(), a.sha256)) { await rm(tmp, { force: true }); throw new ApiError(422, 'hash_mismatch', { offset: 0 }); }
      await rename(tmp, this.path(`files/${id}`));
      await this.db.rows('UPDATE attachments SET complete = true WHERE id = $1', [id]);
      return { offset: now, complete: true };
    } finally { this.busy.delete(id); }
  }

  async readable(p: Principal, id: string) {
    const a = await this.db.one(
      `SELECT 1 FROM attachments a WHERE a.id = $1 AND a.complete AND (a.owner_id = $2 OR EXISTS (
         SELECT 1 FROM message_attachments ma JOIN messages m ON m.id = ma.message_id JOIN conversations c ON c.id = m.conversation_id
         WHERE ma.attachment_id = a.id AND m.deleted_at IS NULL AND $2 IN (c.user_a, c.user_b)))`, [id, p.userId]);
    if (!a) throw new ApiError(404, 'attachment_not_found');
    return `files/${id}`;
  }
}
