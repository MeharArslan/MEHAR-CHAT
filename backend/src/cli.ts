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
