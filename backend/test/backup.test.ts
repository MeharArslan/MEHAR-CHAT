import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { boot, Phone } from './helpers.js';
import { startServer } from '../src/server.js';

it('backup restores into a fresh database and the restored server delivers the waiting message', async () => {
  const w = await boot(), { a, b, c } = await w.pair();
  await a.send(c, b, 'backup wala paigham'); await a.send(c, b, 'dusra');
  const dir = mkdtempSync(join(tmpdir(), 'bk-')), env = { ...process.env, DATABASE_URL: w.cfg.DATABASE_URL, DATA_DIR: w.cfg.DATA_DIR, BACKUP_DIR: dir };
  const out = execFileSync('../deploy/backup.sh', { env }).toString().trim();
  await w.db.rows('CREATE DATABASE restored_copy');
  const target = `${process.env.TEST_PG}/restored_copy`;
  const r = execFileSync('../deploy/restore-test.sh', [out, target]).toString();
  expect(r).toContain('messages 2'); expect(r).toContain('users 2');
  expect(() => execFileSync('../deploy/restore-test.sh', [out, target], { stdio: 'pipe' })).toThrow(); // refuses a non-empty target
  await w.close();
  const s = await startServer({ ...w.cfg, DATABASE_URL: target });
  Object.defineProperty(w, 'srv', { get: () => s });
  Object.defineProperty(w, 'url', { get: () => `http://127.0.0.1:${s.port}` });
  await b.sync();
  expect(b.inbox.map((m) => m.content.text)).toEqual(['backup wala paigham', 'dusra']);
  await s.close();
});
it('admin CLI works end to end', async () => {
  const w = await boot(), env = { ...process.env, DATABASE_URL: w.cfg.DATABASE_URL, DATA_DIR: w.cfg.DATA_DIR, ADMIN_PASSWORD: 'ek-lamba-password' };
  const cli = (...x: string[]) => execFileSync('node', ['dist/cli.js', ...x], { env, stdio: 'pipe' }).toString();
  expect(cli('migrate')).toContain('nothing new'); cli('create-admin', 'malik', 'owner');
  const code = /code: '([^']+)'/.exec(cli('create-user', '03001234567', 'Ahmed', 'Khan'))![1]!;
  const p = new Phone(w, '+923001234567'); await p.activate(code); await p.connect();
  expect(cli('users')).toContain('Ahmed Khan');
  cli('disable', '03001234567'); // another process: the live socket must still be cut
  for (let i = 0; i < 100 && p.sock!.connected; i++) await new Promise((r) => setTimeout(r, 20));
  expect(p.sock!.connected).toBe(false); expect(cli('logs')).toContain('user.disabled');
  expect(() => cli('delete-user', '03001234567')).toThrow();
  p.offline(); await w.close();
});
