// T3's client over stdin and stdout, for the self-test of the Kotlin suites (core/testing OracleCore). One JSON per line:
//   {"core":1,"op":"open","thread":"id" or null}  ->  {"subscription":0}
//   {"core":1,"op":"receive","thread":..,"subscription":0,"value":"raw"}   history {"page","anchor"?}   cursor   view
import { StringDecoder } from 'node:string_decoder';
import { ShellSession, ThreadSession } from './lib/sessions.mjs';

const sessions = new Map();
const key = (r) => `${r.core}/${r.thread ?? ''}`;

async function open(request) {
  let session = sessions.get(key(request));
  if (session === undefined) {
    // A test uses one core at a time, so the cores before are done.
    for (const [old, s] of sessions) if (!old.startsWith(`${request.core}/`)) { await s.close(); sessions.delete(old); }
    session = await (request.thread === null ? new ShellSession() : new ThreadSession(request.thread)).open();
    sessions.set(key(request), session);
    session.latest = 0;
  } else {
    await session.resubscribe();
    session.broken = false;
    session.latest++;
  }
  return { subscription: session.latest };
}

async function handle(request) {
  if (request.op === 'open') return open(request);
  const session = sessions.get(key(request));
  const current = request.subscription === session.latest;
  if (request.op === 'receive') {
    if (!current || session.broken) return {};
    // A chunk T3 cannot decode never reaches its state: the RPC client ends the stream, and T3 subscribes again later.
    try { await session.receive(request.value); } catch (error) { session.broken = true; throw error; }
    return {};
  }
  if (request.op === 'history') { await session.history(request.page, request.anchor); return {}; }
  if (request.op === 'cursor') return { cursor: session.cursor() };
  return { view: session.view() };
}

// Plain chunks and one promise chain: the async iterator of readline can stop reading a Windows pipe.
const decoder = new StringDecoder('utf8');
let rest = '';
let work = Promise.resolve();
async function answer(line) {
  let body;
  try { body = await handle(JSON.parse(line)); } catch (error) { body = { error: String(error.message ?? error).slice(0, 300) }; }
  process.stdout.write(JSON.stringify(body) + '\n');
}
process.stdin.on('data', (chunk) => {
  const lines = (rest + decoder.write(chunk)).split('\n');
  rest = lines.pop();
  for (const line of lines) work = work.then(() => answer(line));
});
process.stdin.on('end', () => process.exit(0));
