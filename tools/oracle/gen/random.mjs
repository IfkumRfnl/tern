// Random sessions: payloads are generated from T3's own schemas with a seed, so every field, union member and odd string
// the contract allows turns up. Ids, ordinals and runs are then drawn from small pools so that events hit each other.
import { Arbitrary, codecOf, contracts, Effect, threadItem } from '../lib/load.mjs';
import * as E from './entities.mjs';
import { EVENT_TYPES, ITEM_TYPES, Server, SYNCHRONIZED } from './server.mjs';
import { UNCOVERED_EVENTS } from './threadSessions.mjs';

function generator(seed) {
  let state = seed >>> 0 || 1;
  const next = () => { state ^= state << 13; state ^= state >>> 17; state ^= state << 5; state >>>= 0; return state / 2 ** 32; };
  return { next, below: (n) => Math.floor(next() * n), pick: (list) => list[Math.floor(next() * list.length)] };
}

const payloadSchema = {};
for (const member of contracts.OrchestrationV2DomainEvent.members) {
  for (const type of 'literals' in member.fields.type ? member.fields.type.literals : [member.fields.type.literal]) payloadSchema[type] = member.fields.payload;
}
const itemSchema = Object.fromEntries(contracts.OrchestrationV2TurnItem.members.map((m) => [m.fields.type.literal, m]));

const arbitraries = new Map();
function sample(schema, seed, count) {
  if (!arbitraries.has(schema)) arbitraries.set(schema, { arbitrary: Arbitrary.schema(schema), codec: codecOf(schema) });
  const { arbitrary, codec } = arbitraries.get(schema);
  return Effect.runSync(Arbitrary.sampleEffect(arbitrary, { count, seed, size: 4 })).map((value) => codec.encode(value));
}

const ISO = /^[+-]?\d{4,6}-\d\d-\d\dT[\d:.]+Z$/;
/** Dates become ordinary dates and lone surrogates a question mark: neither is what these sessions are about. */
export function tame(value) {
  if (typeof value === 'string') return ISO.test(value) ? E.at(value.length * 7 + (value.charCodeAt(value.length - 4) % 50)) : value.toWellFormed().replaceAll('�', '?');
  if (Array.isArray(value)) return value.map(tame);
  if (value === null || typeof value !== 'object') return value;
  return Object.fromEntries(Object.entries(value).map(([key, inner]) => [key.toWellFormed(), tame(inner)]));
}

const POOLS = { run: 4, attempt: 3, node: 3, 'sub': 3, ps: 2, pt: 3, turn: 3, request: 3, message: 5, plan: 2, item: 12, scope: 2, checkpoint: 3, handoff: 2, transfer: 2 };
const ID_POOL = { 'run.created': 'run', 'run.updated': 'run', 'run-attempt.created': 'attempt', 'run-attempt.updated': 'attempt', 'node.updated': 'node',
  'subagent.updated': 'sub', 'provider-session.attached': 'ps', 'provider-session.updated': 'ps', 'provider-thread.updated': 'pt', 'provider-turn.updated': 'turn',
  'runtime-request.updated': 'request', 'message.updated': 'message', 'plan.updated': 'plan', 'turn-item.updated': 'item', 'checkpoint-scope.created': 'scope',
  'checkpoint.captured': 'checkpoint', 'context-handoff.updated': 'handoff', 'context-transfer.created': 'transfer', 'context-transfer.updated': 'transfer' };

function place(payload, type, random) {
  const id = (pool) => `${pool}-${random.below(POOLS[pool])}`;
  const out = { ...payload };
  if (type.startsWith('thread.')) return type === 'thread.visit-recorded' ? out : { ...out, id: E.THREAD };
  if (ID_POOL[type] !== undefined) out.id = id(ID_POOL[type]);
  if ('threadId' in out) out.threadId = E.THREAD;
  if ('runId' in out && (out.runId !== null || random.next() < 0.5)) out.runId = id('run');
  if (type === 'provider-session.detached') out.providerSessionId = id('ps');
  if (type === 'provider-thread.updated' && random.next() < 0.5) out.appThreadId = E.THREAD;
  if (type === 'run-attempt.updated' || type === 'run-attempt.created') out.rootNodeId = id('node');
  if (type !== 'turn-item.updated') return out;
  out.ordinal = random.below(40);
  if ('messageId' in out) out.messageId = id('message');
  if ('subagentId' in out) out.subagentId = id('sub');
  if ('checkpointId' in out) out.checkpointId = id('checkpoint');
  if (out.type === 'run_interrupt_result') out.nodeId = id('node');
  if (out.type === 'user_message') out.inputIntent = random.pick(['turn_start', 'queued_turn', 'steer', 'promoted_queued_to_steer']);
  delete out.deferredWork;
  return out;
}

const decodes = (value) => { try { threadItem.encode(threadItem.decode(structuredClone(value))); return true; } catch { return false; } };

/** [limit] caps a payload, so a session stays readable; the largest ones the schema allows are in the fuzz tests. */
function randomEvent(random, sampleSeed, limit = 6000) {
  const types = EVENT_TYPES.filter((type) => !UNCOVERED_EVENTS.includes(type) && type !== 'thread.deleted');
  for (let attempt = 0; attempt < 20; attempt++) {
    const type = random.next() < 0.45 ? random.pick(['turn-item.updated', 'run.updated', 'message.updated', 'run-attempt.updated', 'subagent.updated']) : random.pick(types);
    const schema = type === 'turn-item.updated' ? itemSchema[random.pick(ITEM_TYPES)] : payloadSchema[type];
    const [value] = sample(schema, sampleSeed + attempt, 1);
    const payload = place(tame(value), type, random);
    if (JSON.stringify(payload).length > limit) continue;
    if (decodes({ kind: 'event', sequence: 1, event: { id: 'e', threadId: E.THREAD, occurredAt: E.at(0), type, payload } })) return { type, payload };
  }
  throw new Error('no usable sample');
}

/** A thread whose items come from the same generator; a third of the sessions start with a bounded window. */
function randomServer(random, seed) {
  const server = new Server({ runs: [0, 1, 2].map((n) => E.run(`run-${n}`, { ordinal: n + 1, status: random.pick(['completed', 'running', 'queued']) })) });
  for (let i = 0; i < 25; i++) {
    const { type, payload } = randomEvent(random, seed * 1000 + i * 50);
    server.event(type, payload, { dedupe: false });
  }
  return server;
}

export async function randomSession(rec, seed, events = 60) {
  const random = generator(seed * 2_654_435_761);
  const server = randomServer(random, seed);
  const window = seed % 3 === 0 ? { last: 5 } : {};
  await rec.values_([server.snapshot(window), SYNCHRONIZED]);
  for (let i = 0; i < events; i++) {
    const { type, payload } = randomEvent(random, seed * 100_000 + i * 50);
    await rec.value(server.event(type, payload, { dedupe: random.next() < 0.7 }), { check: i % 10 === 9 });
  }
  await rec.value(server.snapshot({ compactItems: random.next() < 0.5, dedupe: random.next() < 0.5 }), { check: true });
}

/** Rows of the inbox from T3's shell schema, with pooled ids. */
export async function randomShell(rec, seed, events = 80) {
  const random = generator(seed * 2_654_435_761);
  const shellItem = codecOf(contracts.OrchestrationV2ShellStreamItem);
  let made = seed * 1_000_000;
  const value = (schema, over) => {
    for (;;) {
      const [raw] = sample(schema, ++made, 1);
      const out = { ...tame(raw), ...over };
      if (JSON.stringify(out).length > 5000) continue;
      try { codecOf(schema).encode(codecOf(schema).decode(structuredClone(out))); return out; } catch { /* another sample */ }
    }
  };
  const thread = () => value(contracts.OrchestrationV2ThreadShell, { id: `thread-${random.below(8)}` });
  const project = () => value(contracts.OrchestrationProjectShell, { id: `project-${random.below(3)}`, workspaceRoot: `/work/${random.below(3)}` });
  const distinct = (list) => [...new Map(list.map((entry) => [entry.id, entry])).values()];
  const send = (item, options) => rec.value(JSON.stringify(shellItem.encode(shellItem.decode(item))), options);
  let sequence = 50;
  const snapshot = () => ({ schemaVersion: 2, snapshotSequence: sequence, threads: distinct([thread(), thread(), thread()]), archivedThreads: [], projects: distinct([project(), project()]) });
  await send({ kind: 'snapshot', snapshot: snapshot() });
  await send({ kind: 'snapshot', snapshot: { ...snapshot(), threads: [] }, resolvedRepositoryIdentityRoots: ['/work/0', '/work/1'] });
  await rec.value(SYNCHRONIZED);
  for (let i = 0; i < events; i++) {
    sequence += random.pick([1, 1, 2, 5, 0, -2]);
    const kind = random.next();
    const check = { check: i % 10 === 9 };
    if (kind < 0.55) await send({ kind: 'thread.updated', sequence, location: random.next() < 0.85 ? 'active' : 'archive', thread: thread() }, check);
    else if (kind < 0.7) await send({ kind: 'thread.removed', sequence, location: 'active', threadId: `thread-${random.below(8)}` }, check);
    else if (kind < 0.85) await send({ kind: 'project.updated', sequence, project: project() }, check);
    else if (kind < 0.9) await send({ kind: 'project.removed', sequence, projectId: `project-${random.below(3)}` }, check);
    else await send({ kind: 'snapshot', snapshot: { ...snapshot(), threads: [] }, resolvedRepositoryIdentityRoots: [`/work/${random.below(3)}`] }, { check: true });
  }
}
