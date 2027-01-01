// Goldens for the recordings of fixtures/sessions and fixtures/frames. The values stay in the recording: a V line takes
// the next value of the subscription that its S line names, an H line the HTTP body that its S line lists.
//   S {"threadId":..,"recording":"sessions/delete.jsonl","socket":0,"request":"1"}
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { abbreviate, delta } from '../lib/view.mjs';
import { ShellSession, ThreadSession } from '../lib/sessions.mjs';

/** Subscriptions in the order they were opened, each with its values, and the history pages with the values seen before them. */
export function read(file) {
  const open = new Map();
  const pages = [];
  for (const line of readFileSync(file, 'utf8').split('\n')) {
    if (line === '') continue;
    const entry = JSON.parse(line);
    if (entry.http !== undefined && /\/history\?/.test(entry.http) && entry.status === 200) pages.push(entry);
    if (entry.dir === undefined) continue;
    let message;
    try { message = JSON.parse(entry.text); } catch { continue; }
    // A server since T3 #69969 sends frames that wait for one another as an array.
    for (const frame of Array.isArray(message) ? message : [message]) {
      const key = `${entry.s}/${frame.id ?? frame.requestId}`;
      if (entry.dir === '>' && frame._tag === 'Request' && /subscribe(Thread|Shell)$/.test(frame.tag)) {
        open.set(key, { shell: frame.tag.endsWith('Shell'), socket: entry.s, request: frame.id, input: frame.payload, values: [] });
      } else if (entry.dir === '<' && frame._tag === 'Chunk') open.get(key)?.values.push(...frame.values);
    }
  }
  return { subscriptions: [...open.values()], pages };
}

/** A client always asks for the completion marker. Streams without one never leave the hold, so they are not replayed. */
const usable = (s) => s.input.requestCompletionMarker === true && s.values.some((v) => v.kind === 'synchronized');

function groups(subscriptions) {
  const out = new Map();
  for (const s of subscriptions.filter(usable)) {
    const key = s.shell ? 'shell' : s.input.threadId;
    const fresh = s.input.afterSequence === undefined;
    const list = out.get(key) ?? [];
    if (fresh || list.length === 0) list.push([]);
    list.at(-1).push(s);
    out.set(key, list);
  }
  return [...out].flatMap(([key, list]) => list.filter((g) => g[0].input.afterSequence === undefined).map((group) => ({ key, group })));
}

async function replay(recording, { key, group }, pages, file) {
  const session = await (key === 'shell' ? new ShellSession() : new ThreadSession(key)).open();
  const lines = [];
  let previous = {}, values = 0, checks = 0, since = 0;
  const check = () => {
    if (session.error() !== null) throw new Error(`${recording}: T3 reports ${session.error()}`);
    const view = abbreviate(session.view());
    lines.push(`C ${JSON.stringify({ cursor: session.cursor(), view: delta(previous, view) })}`);
    previous = view;
    since = 0;
    checks++;
  };
  for (const [index, s] of group.entries()) {
    if (index > 0) await session.resubscribe();
    lines.push(`S ${JSON.stringify({ ...(key === 'shell' ? {} : { threadId: key }), recording, socket: s.socket, request: s.request })}`);
    for (const value of s.values) {
      lines.push('V');
      await session.receive(JSON.stringify(value));
      values++;
      if (value.kind === 'synchronized' || ++since >= 50) check();
    }
    check();
  }
  for (const [index, page] of pages.entries()) {
    if (key === 'shell' || !page.http.includes(key)) continue;
    lines.push(`H ${index}`);
    await session.history(page.text);
    check();
  }
  await session.close();
  writeFileSync(file, lines.join('\n') + '\n');
  return { values, checks };
}

export async function recordedSessions(fixtures, out) {
  const summary = {};
  for (const folder of ['sessions', 'frames']) {
    for (const name of readdirSync(join(fixtures, folder)).filter((n) => n.endsWith('.jsonl')).sort()) {
      const { subscriptions, pages } = read(join(fixtures, folder, name));
      for (const [index, group] of groups(subscriptions).entries()) {
        const id = `${folder}-${basename(name, '.jsonl')}-${index}`;
        summary[`recorded/${id}`] = await replay(`${folder}/${name}`, group, pages, join(out, `${id}.txt`));
      }
    }
  }
  return summary;
}
