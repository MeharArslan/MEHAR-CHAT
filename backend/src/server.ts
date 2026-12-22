import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { Admin } from './admin.js';
import { Auth } from './auth.js';
import type { Config } from './config.js';
import { Db } from './db.js';
import { Files } from './files.js';
import { adminApp, publicApp, type Deps } from './http.js';
import { cleanup } from './maintenance.js';
import { Messages } from './messages.js';
import { Push } from './push.js';
import { Realtime } from './realtime.js';
import { log, RateLimiter } from './util.js';

export async function startServer(cfg: Config, push?: (db: Db) => Push) {
  const db = new Db(cfg.DATABASE_URL, cfg.DB_POOL);
  const auth = new Auth(db, cfg), messages = new Messages(db, cfg), files = new Files(db, cfg), limits = new RateLimiter(cfg.RATE_SCALE);
  const admin = new Admin(db, cfg, auth, files);
  await files.init();
  let rt!: Realtime;
  const deps: Deps = { db, cfg, auth, messages, files, admin, limits, rt: () => rt };
  const http = createServer(publicApp(deps)), adminHttp = createServer(adminApp(deps));
  http.requestTimeout = 30 * 60_000; // slow phones uploading large files
  http.headersTimeout = 30_000;
  rt = new Realtime(http, db, auth, messages, push?.(db) ?? new Push(db, cfg.FCM_SERVICE_ACCOUNT), limits, cfg);
  await rt.listen(cfg.DATABASE_URL);
  const listen = (s: typeof http, port: number, host: string) =>
    new Promise<number>((ok, bad) => s.once('error', bad).listen(port, host, () => ok((s.address() as AddressInfo).port)));
  const port = await listen(http, cfg.PORT, cfg.HOST), adminPort = await listen(adminHttp, cfg.ADMIN_PORT, '127.0.0.1');
  const tidy = () => cleanup(db, files, cfg).catch((e) => log('error', 'cleanup_failed', { reason: e.name, code: e.code }));
  const timer = setInterval(tidy, 3_600_000);
  log('info', 'started', { port, adminPort });
  return { port, adminPort, db, admin, files, rt, async close() {
    clearInterval(timer);
    limits.stop();
    await rt.close();
    adminHttp.closeAllConnections();
    await new Promise((r) => adminHttp.close(r));
    await db.pool.end();
  } };
}
