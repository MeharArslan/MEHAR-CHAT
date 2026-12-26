import { z } from 'zod';

const schema = z.object({
  DATABASE_URL: z.string().min(1),
  HOST: z.string().default('127.0.0.1'),
  PORT: z.coerce.number().default(4200),
  ADMIN_PORT: z.coerce.number().default(4201), // always bound to 127.0.0.1
  DATA_DIR: z.string().min(1),
  DB_POOL: z.coerce.number().default(10),
  ACCESS_TTL_MIN: z.coerce.number().default(60),
  SESSION_TTL_DAYS: z.coerce.number().default(90),
  CODE_TTL_HOURS: z.coerce.number().default(72),
  MAX_DEVICES: z.coerce.number().default(3),
  MAX_FILE_MB: z.coerce.number().default(100),
  MAX_STORAGE_GB: z.coerce.number().default(10),
  FILE_RETENTION_DAYS: z.coerce.number().default(30),
  EVENT_RETENTION_DAYS: z.coerce.number().default(60),
  AUDIT_RETENTION_DAYS: z.coerce.number().default(180),
  EDIT_WINDOW_MIN: z.coerce.number().default(15),
  DELETE_WINDOW_MINUTES: z.coerce.number().default(30),
  CONTACT_LOOKUPS_PER_DAY: z.coerce.number().default(10000),
  PUSH_FALLBACK_MS: z.coerce.number().default(5000),
  FCM_SERVICE_ACCOUNT: z.string().optional(), // path to the JSON file, kept outside the repo
  RATE_SCALE: z.coerce.number().default(1),
  FIREBASE_PROJECT_ID: z.string().default('mehar-enterprise'), // Mehar Enterprise Firebase project — one login for chat, monitoring, backup, vault
});
export type Config = z.infer<typeof schema>;
export const loadConfig = (env: Record<string, unknown> = process.env): Config => schema.parse(env);
