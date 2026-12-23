import { createHash, randomBytes, timingSafeEqual, randomInt } from 'node:crypto';
import argon2 from 'argon2';

export class ApiError extends Error {
  constructor(public status: number, public code: string, public extra: Record<string, unknown> = {}) { super(code); }
}

export const sha256 = (v: string | Buffer) => createHash('sha256').update(v).digest();
export const newToken = () => randomBytes(32).toString('base64url');
export const sameBytes = (a: Buffer, b: Buffer) => a.length === b.length && timingSafeEqual(a, b);

/** Six digits, like every other app. Few enough to guess, so five wrong tries end a code (see Auth.wrongCode) and it lives a day at most. */
export const newCode = () => String(randomInt(0, 1_000_000)).padStart(6, '0');
export const MAX_CODE_TRIES = 5;
export const normalizeCode = (c: string) => c.toUpperCase().replace(/[^A-Z0-9]/g, '');

const ARGON = { type: argon2.argon2id, memoryCost: 19456, timeCost: 2, parallelism: 1 } as const;
export const hashSecret = (s: string) => argon2.hash(s, ARGON);
let dummy: Promise<string> | undefined;
/** Always does the same amount of work, so a missing account is not faster than a wrong PIN. */
export async function verifySecret(hash: string | null | undefined, s: string) {
  if (hash) return argon2.verify(hash, s);
  await argon2.verify(await (dummy ??= hashSecret('dummy-value')), s);
  return false;
}

/** Accepts +923001234567, 00923001234567 and the local form 03001234567. */
export function normalizePhone(input: string): string {
  let p = input.replace(/[\s()-]/g, '');
  if (p.startsWith('00')) p = '+' + p.slice(2);
  else if (/^03\d{9}$/.test(p)) p = '+92' + p.slice(1);
  if (!/^\+[1-9]\d{7,14}$/.test(p)) throw new ApiError(400, 'invalid_phone');
  return p;
}

export function assertStrongPin(pin: string) {
  const digits = /^\d+$/.test(pin);
  const step = digits ? Number(pin[1]) - Number(pin[0]) : NaN;
  const run = digits && Math.abs(step) <= 1 && [...pin].every((c, i) => i === 0 || Number(c) - Number(pin[i - 1]) === step);
  if (pin.length < 6 || pin.length > 64 || run || /^(.)\1+$/.test(pin)) throw new ApiError(400, 'weak_pin');
}

const COMMON = /^(password|pass|qwerty|asdf|admin|welcome|iloveyou|pakistan|mehar|letmein|abc)[\W\d_]*$/i;
/** Strong enough to protect an account on its own: a new phone may sign in with it. */
export const isPassword = (s: string) => s.length >= 8 && s.length <= 64 && /\p{L}/u.test(s) && /[^\p{L}]/u.test(s) && new Set(s).size >= 5 && !COMMON.test(s);

/** Fixed-window counters in memory. Enough for one process; swap for Redis if this ever runs as several. */
export class RateLimiter {
  private hits = new Map<string, { n: number; until: number }>();
  private timer = setInterval(() => this.sweep(), 60_000).unref();
  constructor(private scale = 1) {}
  private sweep() { const now = Date.now(); for (const [k, v] of this.hits) if (v.until <= now) this.hits.delete(k); }
  take(key: string, max: number, windowMs: number, cost = 1) {
    const now = Date.now();
    let h = this.hits.get(key);
    if (!h || h.until <= now) this.hits.set(key, (h = { n: 0, until: now + windowMs }));
    h.n += cost;
    if (h.n > max * this.scale) throw new ApiError(429, 'rate_limited', { retryAfterMs: h.until - now });
  }
  stop() { clearInterval(this.timer); }
}

/** Structured log. Callers pass only ids, codes and timings: never bodies, phones, tokens or ciphertext. */
export const log = (level: 'info' | 'error', event: string, fields: Record<string, unknown> = {}) => {
  if (process.env.LOG_SILENT !== '1') process.stdout.write(JSON.stringify({ t: new Date().toISOString(), level, event, ...fields }) + '\n');
};
