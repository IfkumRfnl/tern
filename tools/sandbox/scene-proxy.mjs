// The demo scenes' front door: listens on 127.0.0.1:<listen> (4783, where the debug app looks) and passes everything
// to the demo server on 127.0.0.1:<target> (4785), changing only what scene-patch.mjs names. Host, query and every
// header go through as they came, so pairing, tokens and DPoP proofs are the app's own. No extension is offered on
// the socket: frames go uncompressed both ways.
// Usage: node scene-proxy.mjs <listen> <target> <scenes.json>
import { readFileSync, statSync } from 'node:fs';
import { createServer, request } from 'node:http';
import { connect } from 'node:net';
import { goalAfter, makePatcher } from './scene-patch.mjs';
import { MessageReader, textFrame } from './wsframes.mjs';

const [listen, target, scenesFile] = process.argv.slice(2).map((a, i) => (i < 2 ? Number(a) : a));
const ALLOWED = [4783, 4784, 4785, 4786];
if (!ALLOWED.includes(listen) || !ALLOWED.includes(target) || listen === target) throw new Error('only between the isolated ports 4783-4786');
const PART = '\u001e';
const PART_CHARS = 256 * 1024;

let scenes = { subagents: {}, goals: {} };
let scenesStamp = -1;
let patch = makePatcher(scenes);
/** The manifest scenes.mjs writes; read again when it changes. Goal changes the app asks for live in memory only. */
function current() {
  try {
    const stamp = statSync(scenesFile).mtimeMs;
    if (stamp !== scenesStamp) {
      scenes = JSON.parse(readFileSync(scenesFile, 'utf8'));
      scenesStamp = stamp;
      patch = makePatcher(scenes);
    }
  } catch {}
  return patch;
}

function rewriteText(text) {
  if (!text.startsWith('{') && !text.startsWith('[')) return null;
  let value;
  try {
    value = JSON.parse(text);
  } catch {
    return null;
  }
  return current()(value) ? JSON.stringify(value) : null;
}

// HTTP: JSON answers from the orchestration API are read whole and patched; everything else streams through.
const server = createServer((req, res) => {
  const patchable = req.method === 'GET' && req.url.startsWith('/api/orchestration/');
  const headers = { ...req.headers };
  if (patchable) headers['accept-encoding'] = 'identity';
  const up = request({ host: '127.0.0.1', port: target, method: req.method, path: req.url, headers }, (answer) => {
    const json = patchable && String(answer.headers['content-type'] ?? '').includes('json');
    if (!json) {
      res.writeHead(answer.statusCode, answer.rawHeaders);
      return answer.pipe(res);
    }
    const chunks = [];
    answer.on('data', (c) => chunks.push(c));
    answer.on('end', () => {
      const body = Buffer.concat(chunks).toString('utf8');
      const out = Buffer.from(rewriteText(body) ?? body, 'utf8');
      const h = { ...answer.headers, 'content-length': String(out.length) };
      delete h['transfer-encoding'];
      res.writeHead(answer.statusCode, h);
      res.end(out);
    });
  });
  up.on('error', () => { if (!res.headersSent) res.writeHead(502); res.end(); });
  req.pipe(up);
});

// Socket: the upgrade goes through byte for byte, without the extension offer. The client's frames are passed on as
// they are (only read, for /goal); the server's are joined, patched, and sent on whole when changed.
server.on('upgrade', (req, socket, head) => {
  const lines = [`${req.method} ${req.url} HTTP/1.1`];
  for (let i = 0; i < req.rawHeaders.length; i += 2) {
    if (req.rawHeaders[i].toLowerCase() !== 'sec-websocket-extensions') lines.push(`${req.rawHeaders[i]}: ${req.rawHeaders[i + 1]}`);
  }
  const up = connect(target, '127.0.0.1', () => up.write(lines.join('\r\n') + '\r\n\r\n' + (head?.length ? head.toString('binary') : ''), 'binary'));
  let handshake = Buffer.alloc(0);
  let open = false;
  const serverText = joiner((whole, raws) => {
    const changed = rewriteText(whole);
    return changed === null ? Buffer.concat(raws) : asParts(changed);
  });
  const clientText = joiner((whole) => { onClientMessage(whole); return null; });
  const fromServer = new MessageReader((m) => socket.write(m.opcode === 1 ? serverText(m) ?? Buffer.alloc(0) : m.raw), (f) => socket.write(f.raw));
  const fromClient = new MessageReader((m) => { if (m.opcode === 1) clientText(m); }, () => {});
  up.on('data', (chunk) => {
    if (open) return fromServer.push(chunk);
    handshake = Buffer.concat([handshake, chunk]);
    const end = handshake.indexOf('\r\n\r\n');
    if (end < 0) return;
    socket.write(handshake.subarray(0, end + 4));
    open = true;
    if (handshake.length > end + 4) fromServer.push(handshake.subarray(end + 4));
  });
  socket.on('data', (chunk) => {
    up.write(chunk);
    try { fromClient.push(chunk); } catch {}
  });
  const close = () => { socket.destroy(); up.destroy(); };
  up.on('close', close);
  up.on('error', close);
  socket.on('close', close);
  socket.on('error', close);
});

/** Per socket and direction: holds parts (U+001E first) until their message is whole, then `onWhole(text, raws)`. */
function joiner(onWhole) {
  let parts = '';
  let raws = [];
  return (m) => {
    const text = m.data.toString('utf8');
    raws.push(m.raw);
    if (text.startsWith(PART)) {
      parts += text.slice(1);
      return Buffer.alloc(0);
    }
    const whole = parts + text;
    const held = raws;
    parts = '';
    raws = [];
    return onWhole(whole, held);
  };
}

function asParts(text) {
  const out = [];
  for (let i = 0; i < text.length; i += PART_CHARS) {
    const last = i + PART_CHARS >= text.length;
    out.push(textFrame((last ? '' : PART) + text.slice(i, i + PART_CHARS)));
  }
  return Buffer.concat(out);
}

/** A `/goal` message to a thread with a demo goal changes the goal the proxy reports; the message itself goes on. */
function onClientMessage(whole) {
  try {
    const m = JSON.parse(whole);
    const c = m?._tag === 'Request' && m.tag === 'orchestration.dispatchCommand' ? m.payload : null;
    current();
    if (c?.type !== 'message.dispatch' || !Object.hasOwn(scenes.goals ?? {}, c.threadId)) return;
    const next = goalAfter(scenes.goals[c.threadId], c.text);
    if (next === undefined) return;
    scenes.goals[c.threadId] = next;
    patch = makePatcher(scenes);
    console.log(`goal of ${c.threadId}: ${next === null ? 'cleared' : next.status}`);
  } catch {}
}

server.listen(listen, '127.0.0.1', () => console.log(`scene proxy 127.0.0.1:${listen} -> 127.0.0.1:${target}, scenes ${scenesFile}`));
