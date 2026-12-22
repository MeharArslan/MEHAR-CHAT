import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import pg from 'pg';
import { log } from './util.js';

pg.types.setTypeParser(20, Number); // bigint: sequences and sizes stay far below 2^53

export type Emit = { room: string; event: string; data: unknown };
/** A transaction that collects change-feed events and sends live events only after COMMIT. */
export class Tx {
  readonly after: (() => void)[] = [];
  private events: { userId: string; type: string; payload: Record<string, unknown> }[] = [];
  constructor(readonly c: pg.PoolClient) {}
  async rows<T extends pg.QueryResultRow = any>(sql: string, args: unknown[] = []) { return (await this.c.query<T>(sql, args)).rows; }
  async one<T extends pg.QueryResultRow = any>(sql: string, args: unknown[] = []) { return (await this.rows<T>(sql, args))[0]; }
  addEvent(userId: string, type: string, payload: Record<string, unknown>) { this.events.push({ userId, type, payload }); }
  async flushEvents(emit: (e: Emit) => void) {
    // Sorted users = one lock order. The row lock also makes commit order equal seq order, so no phone can skip an event.
    this.events.sort((a, b) => (a.userId < b.userId ? -1 : a.userId > b.userId ? 1 : 0));
    for (const e of this.events) {
      const r = await this.one('UPDATE users SET event_seq = event_seq + 1 WHERE id = $1 RETURNING event_seq', [e.userId]);
      await this.rows('INSERT INTO user_events (user_id, seq, type, payload) VALUES ($1,$2,$3,$4)', [e.userId, r.event_seq, e.type, e.payload]);
      this.after.push(() => emit({ room: `user:${e.userId}`, event: e.type, data: { seq: r.event_seq, ...e.payload } }));
    }
  }
}

export class Db {
  readonly pool: pg.Pool;
  emit: (e: Emit) => void = () => {};
  constructor(url: string, max = 10) {
    this.pool = new pg.Pool({ connectionString: url, max, statement_timeout: 15_000 });
    this.pool.on('error', (e) => log('error', 'db_idle_error', { code: (e as any).code }));
  }
  async rows<T extends pg.QueryResultRow = any>(sql: string, args: unknown[] = []) { return (await this.pool.query<T>(sql, args)).rows; }
  async one<T extends pg.QueryResultRow = any>(sql: string, args: unknown[] = []) { return (await this.rows<T>(sql, args))[0]; }
  async tx<T>(fn: (t: Tx) => Promise<T>): Promise<T> {
    for (let attempt = 0; ; attempt++) {
      const c = await this.pool.connect();
      const t = new Tx(c);
      let result: T;
      try {
        await c.query('BEGIN');
        result = await fn(t);
        await t.flushEvents((e) => this.emit(e));
        await c.query('COMMIT');
      } catch (e: any) {
        await c.query('ROLLBACK').catch(() => {});
        if ((e.code === '40P01' || e.code === '40001') && attempt < 3) continue; // finally releases the client first
        throw e;
      } finally { c.release(); }
      for (const f of t.after) f();
      return result;
    }
  }
}

export async function migrate(db: Db) {
  const dir = join(fileURLToPath(new URL('.', import.meta.url)), '..', 'migrations');
  const c = await db.pool.connect();
  try {
    await c.query('SELECT pg_advisory_lock(727001)');
    await c.query('CREATE TABLE IF NOT EXISTS schema_migrations (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())');
    const done = new Set((await c.query('SELECT name FROM schema_migrations')).rows.map((r) => r.name));
    const applied: string[] = [];
    for (const f of (await readdir(dir)).filter((f) => f.endsWith('.sql')).sort()) {
      if (done.has(f)) continue;
      await c.query('BEGIN');
      try {
        await c.query(await readFile(join(dir, f), 'utf8'));
        await c.query('INSERT INTO schema_migrations (name) VALUES ($1)', [f]);
        await c.query('COMMIT');
        applied.push(f);
      } catch (e) { await c.query('ROLLBACK'); throw e; }
    }
    return applied;
  } finally { await c.query('SELECT pg_advisory_unlock(727001)').catch(() => {}); c.release(); }
}
