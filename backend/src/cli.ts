import { Push } from './push.js';
import { createWriteStream } from 'node:fs';
import { mkdir, open, rename, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { pipeline } from 'node:stream/promises';
import { createInterface } from 'node:readline/promises';
import { Admin, type Role } from './admin.js';
import { Auth } from './auth.js';
import { loadConfig } from './config.js';
import { Db, migrate } from './db.js';
import { Files } from './files.js';
import { ApiError } from './util.js';

const HELP = `mehar-chat admin (run on the VPS)
  migrate                              create or update database tables
  create-admin <username> <role>       role: owner | operator | viewer (asks for the password)
  create-user <phone> <name...>        prints a one-time activation code
  code <phone> activate|new_device|recovery
  inviter <phone> on|off               may invite people from inside the app
  special <phone> on|off               extra privacy switches only this person gets
  publish-app < app.apk                puts the APK behind the 'Install the app' button of invitations
  set-push < key.json                  Firebase service-account key: notifications while the app is closed
  check-push                           asks Google whether that key works
  crashes [n]                          crash reports people agreed to send
  users | devices <phone> | logs
  disable <phone> | enable <phone>
  revoke-device <phone> <deviceId>
  delete-user <phone> --yes            permanent`;

const cfg = loadConfig(), db = new Db(cfg.DATABASE_URL, 2), files = new Files(db, cfg), admin = new Admin(db, cfg, new Auth(db, cfg), files);
const [cmd, a, b, ...rest] = process.argv.slice(2);
const arg = (v?: string) => { if (!v) throw new ApiError(400, 'missing_argument'); return v; };
try {
  if (cmd === 'migrate') console.log('applied:', (await migrate(db)).join(', ') || 'nothing new');
  else if (cmd === 'create-admin') {
    if (!['owner', 'operator', 'viewer'].includes(arg(b))) throw new ApiError(400, 'bad_role');
    let pw = process.env.ADMIN_PASSWORD;
    if (!pw) { const rl = createInterface({ input: process.stdin, output: process.stdout }); pw = await rl.question('Password (12+ characters, visible while typing): '); rl.close(); }
    await admin.createAdmin(arg(a), pw, b as Role, 'cli');
    console.log('admin created');
  } else if (cmd === 'create-user') console.log(await admin.createUser(arg(a), [arg(b), ...rest].join(' '), 'cli'));
  else if (cmd === 'code') {
    if (!['activate', 'new_device', 'recovery'].includes(arg(b))) throw new ApiError(400, 'bad_purpose');
    console.log(await admin.issueCode(await admin.userIdByPhone(arg(a)), b as 'activate', 'cli'));
  } else if (cmd === 'inviter') {
    if (b !== 'on' && b !== 'off') throw new ApiError(400, 'say on or off');
    await admin.setInviter(await admin.userIdByPhone(arg(a)), b === 'on', 'cli'); console.log('done');
  } else if (cmd === 'special') {
    if (b !== 'on' && b !== 'off') throw new ApiError(400, 'say on or off');
    await admin.setSpecial(await admin.userIdByPhone(arg(a)), b === 'on', 'cli'); console.log('done');
  } else if (cmd === 'publish-app') {
    const dir = join(cfg.DATA_DIR, 'public'), tmp = join(dir, 'new.apk'); await mkdir(dir, { recursive: true });
    await pipeline(process.stdin, createWriteStream(tmp, { mode: 0o600 }));
    const f = await open(tmp), head = Buffer.alloc(4); const { size } = await f.stat(); await f.read(head, 0, 4, 0); await f.close();
    if (head.toString('latin1') !== 'PK\x03\x04' || size < 1_000_000) { await rm(tmp); throw new ApiError(400, 'this is not an APK file'); }
    await rename(tmp, join(dir, 'mehar-chat.apk')); console.log(`published, ${(size / 1e6).toFixed(1)} MB: open /app on the server address to check`);
  } else if (cmd === 'check-push') {
    const r = await new Push(db, cfg.FCM_SERVICE_ACCOUNT).check(); if (r !== 'ok') throw new Error(r);
    console.log(`push works: Google accepts the key. Phones registered: ${(await db.rows('SELECT 1 FROM device_tokens')).length}`);
  } else if (cmd === 'crashes') {
    for (const c of await db.rows('SELECT * FROM crash_reports ORDER BY id DESC LIMIT $1', [Number(a) || 5])) console.log(`--- ${c.created_at.toISOString()} app ${c.app}, ${c.phone_model}, Android ${c.android}\n${c.trace}\n`);
  } else if (cmd === 'users') console.table(await admin.users());
  else if (cmd === 'devices') console.table(await admin.devices(await admin.userIdByPhone(arg(a))));
  else if (cmd === 'logs') console.table(await admin.logs(50));
  else if (cmd === 'disable' || cmd === 'enable') { await admin.setEnabled(await admin.userIdByPhone(arg(a)), cmd === 'enable', 'cli'); console.log('done'); }
  else if (cmd === 'revoke-device') { await admin.revokeDevice(await admin.userIdByPhone(arg(a)), arg(b), 'cli'); console.log('done'); }
  else if (cmd === 'delete-user') {
    if (b !== '--yes') throw new ApiError(400, 'add --yes to confirm: this is permanent');
    await admin.deleteUser(await admin.userIdByPhone(arg(a)), 'cli'); console.log('deleted');
  } else console.log(HELP);
} catch (e) {
  console.error('error:', e instanceof ApiError ? e.code : (e as Error).message);
  process.exitCode = 1;
} finally { await db.pool.end(); }
