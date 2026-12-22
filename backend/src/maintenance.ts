import { readdir, stat } from 'node:fs/promises';
import type { Config } from './config.js';
import type { Db } from './db.js';
import type { Files } from './files.js';

/** Retention. Runs hourly inside the server process. */
export async function cleanup(db: Db, files: Files, cfg: Config) {
  const old = await db.rows(
    `DELETE FROM attachments a WHERE a.created_at < now() - $1 * interval '1 day'
       OR (a.created_at < now() - interval '1 day' AND NOT EXISTS (SELECT 1 FROM message_attachments m WHERE m.attachment_id = a.id)) RETURNING id`, [cfg.FILE_RETENTION_DAYS]);
  await files.remove(old.flatMap((r) => [`files/${r.id}`, `partial/${r.id}`]));
  // Files whose database row is gone (a crash between the two steps).
  for (const dir of ['files', 'partial']) {
    const names = (await readdir(files.path(dir))).filter((n) => /^[0-9a-f-]{36}$/.test(n));
    if (!names.length) continue;
    const known = new Set((await db.rows('SELECT id FROM attachments WHERE id = ANY($1::uuid[])', [names])).map((r) => r.id));
    for (const n of names) {
      const s = await stat(files.path(`${dir}/${n}`)).catch(() => null);
      if (s && !known.has(n) && Date.now() - s.mtimeMs > 3_600_000) await files.remove([`${dir}/${n}`]);
    }
  }
  await db.rows(`DELETE FROM user_events WHERE created_at < now() - $1 * interval '1 day'`, [cfg.EVENT_RETENTION_DAYS]);
  await db.rows(`DELETE FROM audit_logs WHERE created_at < now() - $1 * interval '1 day'`, [cfg.AUDIT_RETENTION_DAYS]);
  await db.rows(`DELETE FROM authentication_sessions WHERE expires_at < now() OR revoked_at < now() - interval '7 days'`);
  await db.rows('DELETE FROM admin_sessions WHERE expires_at < now()');
  await db.rows(`DELETE FROM activation_codes WHERE expires_at < now() - interval '7 days' OR used_at < now() - interval '30 days'`);
  await db.rows(`DELETE FROM code_requests WHERE created_at < now() - interval '3 days'`);
  await db.rows(`DELETE FROM crash_reports WHERE created_at < now() - interval '60 days'`);
  await db.rows('DELETE FROM contact_lookup_usage WHERE day < current_date - 2');
  return { attachments: old.length };
}
