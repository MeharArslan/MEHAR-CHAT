import { createRequire } from 'node:module';
const { io } = createRequire(process.cwd() + '/package.json')('socket.io-client');
const url = 'https://meharchat.duckdns.org', b = (s) => Buffer.from(s).toString('base64');
const r = await fetch(url + '/v1/auth/activate', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ phone: '03001234568', code: process.argv[2], pin: '739154',
  device: { name: 'ci', suite: 'olm-v1', identity: b('id'), keys: { reusable: [{ slot: 'fallback', keyId: 'a', data: b('k') }], oneTime: [] } } }) });
if (r.status !== 201) throw new Error('activate ' + r.status + ' ' + (await r.text()));
const s = io(url, { auth: { token: (await r.json()).accessToken }, transports: ['websocket'], reconnection: false });
await new Promise((ok, bad) => { s.on('ready', ok); s.on('connect_error', bad); setTimeout(() => bad(new Error('no socket')), 10000).unref(); });
console.log('activated and connected over wss'); s.close();
