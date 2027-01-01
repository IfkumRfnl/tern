// A slow line in front of the test server. Plain on one port, TLS on another. Every byte waits for half a round trip each way,
// and a new connection for one round trip. GET /control on the third port: ?near=160 and ?far=160 (round trips), ?gone=1 (the plain port swallows everything), ?dead=1 (what is open now goes silent), ?count=1.
import net from 'node:net'; import http from 'node:http'; import https from 'node:https'; import http2 from 'node:http2'; import fs from 'node:fs';
const [target, plain, tls, control, dir] = process.argv.slice(2);
const trip = { near: 160, far: 160 }; let gone = false, seen = [], open = new Set();
const late = (pair, from, to, first) => {
  const rtt = trip[pair.way];
  // One timer at a time: two that are due together may fire in any order.
  const queue = [], began = Date.now(); let timer = null;
  const drain = () => {
    timer = null;
    while (queue.length && queue[0].at <= Date.now()) { const { data } = queue.shift(); if (!pair.dead && !to.destroyed) data ? to.write(data) : to.end(); }
    if (queue.length) timer = setTimeout(drain, Math.max(1, queue[0].at - Date.now()));
  };
  const put = (data) => { if (pair.dead) return; const now = Date.now(); queue.push({ data, at: Math.max(queue.at(-1)?.at ?? 0, now + rtt / 2 + (first && now - began < rtt ? rtt : 0)) }); timer ??= setTimeout(drain, queue[0].at - now); };
  from.on('data', put);
  from.on('end', () => put(null));
  from.on('error', () => { if (!pair.dead) to.destroy(); });
  from.on('close', () => setTimeout(() => { open.delete(pair); to.destroy(); }, pair.dead ? 0 : rtt / 2 + 5));
};
const line = (way, port, to) => net.createServer((c) => { const s = net.connect(to, '127.0.0.1'); c.setNoDelay(); s.setNoDelay(); const pair = { way, dead: way === 'near' && gone }; open.add(pair); late(pair, c, s, true); late(pair, s, c, false); }).listen(port, '127.0.0.1');
// Counts, and ends TLS.
const note = (r) => seen.push(`${r.headers.upgrade ? 'SOCKET' : r.method} ${r.url.split('?')[0]}${r.headers.dpop || /[?&]dpop=/.test(r.url) ? ' signed' : ''}`);
const clean = (h, secure) => { const o = {}; for (const [k, v] of Object.entries(h)) if (!k.startsWith(':')) o[k] = v; if (h[':authority']) o.host = h[':authority']; if (secure) o['x-forwarded-proto'] = 'https'; return o; };
const agent = new http.Agent({ keepAlive: true });
const web = (secure) => (q, a) => { note(q); const p = http.request({ host: '127.0.0.1', port: target, method: q.method, path: q.url, headers: clean(q.headers, secure), agent }, (r) => { const h = { ...r.headers }; for (const k of ['connection', 'keep-alive', 'transfer-encoding']) delete h[k]; a.writeHead(r.statusCode, h); r.pipe(a); }); p.on('error', () => a.destroy()); q.pipe(p); };
const up = (secure) => (q, c, head) => { note(q); const s = net.connect(target, '127.0.0.1', () => { s.setNoDelay(); s.write(`GET ${q.url} HTTP/1.1\r\n` + Object.entries(clean(q.headers, secure)).map(([k, v]) => `${k}: ${v}\r\n`).join('') + '\r\n'); s.write(head); s.pipe(c); c.pipe(s); }); s.on('error', () => c.destroy()); c.on('error', () => s.destroy()); c.on('close', () => s.destroy()); };
const inner = http.createServer(web(false)).on('upgrade', up(false)).listen(+plain + 1000, '127.0.0.1');
const innerTls = http2.createSecureServer({ allowHTTP1: true, key: fs.readFileSync(`${dir}/key.pem`), cert: fs.readFileSync(`${dir}/cert.pem`) }, web(true)).on('upgrade', up(true)).listen(+tls + 1000, '127.0.0.1');
line('near', +plain, +plain + 1000); line('far', +tls, +tls + 1000);
http.createServer((q, a) => { const u = new URL(q.url, 'http://x').searchParams; for (const w of ['near', 'far']) if (u.has(w)) trip[w] = +u.get(w); if (u.has('gone')) gone = u.get('gone') === '1'; if (u.has('dead')) for (const p of open) p.dead = true; const s = seen; if (u.has('count')) seen = []; a.end(s.join('\n')); }).listen(+control, '127.0.0.1');
process.on('uncaughtException', (e) => console.error(e.message));
