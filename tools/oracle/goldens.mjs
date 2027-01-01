// Writes every golden of the sync core under fixtures/core. Node is needed only for this, not for the Kotlin tests.
//   scripts\g.ps1 -Exec node tools\oracle\goldens.mjs [output folder]
import { mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { root, T3_REF, contracts } from './lib/load.mjs';
import { SPEC, THREE_STATE } from './lib/view.mjs';
import * as E from './gen/entities.mjs';
import { EVENT_TYPES, ITEM_TYPES } from './gen/server.mjs';
import { Recorder } from './gen/record.mjs';
import { THREAD_SESSIONS, UNCOVERED_EVENTS } from './gen/threadSessions.mjs';
import { SYNC_SESSIONS } from './gen/syncSessions.mjs';
import { SHELL_SESSIONS, snapshotRequired } from './gen/shellSessions.mjs';
import { randomSession, randomShell } from './gen/random.mjs';
import { allFieldsShell, allFieldsThread } from './gen/allFields.mjs';
import { recordedSessions } from './gen/recorded.mjs';
import { coverage } from './gen/coverage.mjs';

const out = process.argv[2] ?? join(root, 'fixtures', 'core');
const THREADS = 18, SHELLS = 6;

const folder = (name) => { const path = join(out, name); rmSync(path, { recursive: true, force: true }); mkdirSync(path, { recursive: true }); return path; };
const summary = {};

async function write(kind, dir, name, session) {
  const rec = kind === 'thread' ? await Recorder.thread(E.THREAD) : await Recorder.shell();
  try {
    await session(rec);
    summary[`${kind}/${name}`] = await rec.finish(join(dir, `${name}.txt`));
  } catch (cause) {
    console.error(kind, name, 'failed:', String(cause.message).slice(0, 1500), String(cause.stack).match(/oracle\/\w+\/\w+\.mjs:\d+/g));
    process.exit(1);
  }
}

const threads = folder('thread');
for (const [name, session] of Object.entries({ ...THREAD_SESSIONS, ...SYNC_SESSIONS, 'all-fields': allFieldsThread })) await write('thread', threads, name, session);
for (let seed = 1; seed <= THREADS; seed++) await write('thread', threads, `random-${String(seed).padStart(2, '0')}`, (rec) => randomSession(rec, seed));
const shells = folder('shell');
for (const [name, session] of Object.entries({ ...SHELL_SESSIONS, 'snapshot-required': snapshotRequired, 'all-fields': allFieldsShell })) await write('shell', shells, name, session);
for (let seed = 1; seed <= SHELLS; seed++) await write('shell', shells, `random-${String(seed).padStart(2, '0')}`, (rec) => randomShell(rec, seed));
Object.assign(summary, await recordedSessions(join(root, 'fixtures'), folder('recorded')));

writeFileSync(join(out, 'view.json'), JSON.stringify({ t3Ref: T3_REF, threeState: THREE_STATE, spec: SPEC }, null, 1) + '\n');
const schema = { events: EVENT_TYPES, items: ITEM_TYPES, notCovered: UNCOVERED_EVENTS,
  shell: contracts.OrchestrationV2ShellStreamItemBase.members.map((m) => m.fields.kind.literal) };
writeFileSync(join(out, 'coverage.json'), JSON.stringify({ t3Ref: T3_REF, schema, ...coverage(join(root, 'fixtures'), out), sessions: summary }, null, 1) + '\n');

const bytes = (dir) => readdirSync(dir, { withFileTypes: true }).reduce((sum, e) => sum + (e.isDirectory() ? bytes(join(dir, e.name)) : statSync(join(dir, e.name)).size), 0);
console.log(`${Object.keys(summary).length} sessions, ${bytes(out)} bytes`);
const { events, items, viewFieldsWithoutValue } = JSON.parse(readFileSync(join(out, 'coverage.json'), 'utf8'));
console.log('events without a value:', EVENT_TYPES.filter((t) => !events[t]), 'items without a value:', ITEM_TYPES.filter((t) => !items[t]));
console.log('view fields without a value:', viewFieldsWithoutValue);
process.exit(0);
