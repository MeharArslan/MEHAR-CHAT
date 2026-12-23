import { readFileSync } from 'node:fs';
import { importPKCS8, SignJWT } from 'jose';
import type { Db } from './db.js';
import { log } from './util.js';

/**
 * Free FCM HTTP v1. The payload only says "wake up": no sender, no text, no chat id.
 * The phone then syncs, decrypts and builds the notification itself.
 */
export class Push {
  private sa?: { client_email: string; private_key: string; project_id: string; token_uri: string };
  private token?: { value: string; until: number };
  constructor(private db: Db, file?: string, private endpoint = 'https://fcm.googleapis.com') {
    if (file) this.sa = JSON.parse(readFileSync(file, 'utf8'));
  }
  get enabled() { return !!this.sa; }

  private async access() {
    if (this.token && this.token.until > Date.now()) return this.token.value;
    const sa = this.sa!;
    const jwt = await new SignJWT({ scope: 'https://www.googleapis.com/auth/firebase.messaging' })
      .setProtectedHeader({ alg: 'RS256' }).setIssuer(sa.client_email).setAudience(sa.token_uri).setIssuedAt().setExpirationTime('1h')
      .sign(await importPKCS8(sa.private_key, 'RS256'));
    const r = await fetch(sa.token_uri, { method: 'POST', signal: AbortSignal.timeout(10_000),
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: jwt }) });
    if (!r.ok) throw new Error(`oauth_${r.status}`);
    const j = (await r.json()) as { access_token: string; expires_in: number };
    this.token = { value: j.access_token, until: Date.now() + (j.expires_in - 120) * 1000 };
    return this.token.value;
  }

  /** Asks Google to check a message without sending it. The made-up address must be refused, but the key must not be. */
  async check() {
    if (!this.sa) return 'no push key is set';
    try {
      const r = await fetch(`${this.endpoint}/v1/projects/${this.sa.project_id}/messages:send`, {
        method: 'POST', signal: AbortSignal.timeout(10_000), headers: { authorization: `Bearer ${await this.access()}`, 'content-type': 'application/json' },
        body: JSON.stringify({ validate_only: true, message: { token: 'not-a-phone', data: { type: 'sync' } } }),
      });
      if (r.ok || r.status === 400 || (r.status === 404 && (await r.text()).includes('UNREGISTERED'))) return 'ok';
      return `Google refused the key (${r.status})`;
    } catch (e) { return `Google refused the key or cannot be reached (${(e as Error).message})`; }
  }

  async wake(deviceId: string) {
    if (!this.sa) return;
    const row = await this.db.one('SELECT token FROM device_tokens WHERE device_id = $1', [deviceId]);
    if (!row) return;
    for (let attempt = 0; attempt < 4; attempt++) {
      if (attempt) await new Promise((r) => setTimeout(r, 1000 * 2 ** attempt).unref());
      try {
        const r = await fetch(`${this.endpoint}/v1/projects/${this.sa.project_id}/messages:send`, {
          method: 'POST', signal: AbortSignal.timeout(10_000),
          headers: { authorization: `Bearer ${await this.access()}`, 'content-type': 'application/json' },
          body: JSON.stringify({ message: { token: row.token, data: { type: 'sync' }, android: { priority: 'HIGH', ttl: '2419200s' } } }), // no collapse_key: Google limits those to a few an hour per phone
        });
        if (r.ok) return;
        const body = await r.text();
        if (r.status === 404 || body.includes('UNREGISTERED')) {
          await this.db.rows('DELETE FROM device_tokens WHERE device_id = $1 AND token = $2', [deviceId, row.token]);
          return;
        }
        if (r.status === 401) { this.token = undefined; continue; }
        if (r.status !== 429 && r.status < 500) { log('error', 'push_rejected', { status: r.status }); return; }
      } catch (e) { log('error', 'push_failed', { attempt, reason: (e as Error).name }); }
    }
  }
}
