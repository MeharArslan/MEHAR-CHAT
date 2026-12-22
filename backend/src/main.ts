import { loadConfig } from './config.js';
import { startServer } from './server.js';
import { log } from './util.js';

const s = await startServer(loadConfig());
let stopping = false;
for (const sig of ['SIGINT', 'SIGTERM'] as const) process.on(sig, async () => {
  if (stopping) return;
  stopping = true;
  setTimeout(() => process.exit(1), 10_000).unref();
  await s.close();
  process.exit(0);
});
process.on('unhandledRejection', (e) => log('error', 'unhandled', { reason: (e as Error)?.name, code: (e as any)?.code }));
