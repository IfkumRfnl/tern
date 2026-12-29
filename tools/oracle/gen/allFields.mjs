// Sessions in which every optional field of every record has a value. What the hand-written entities leave out is taken
// from T3's schema of that field, so no field of the view is unchecked because nobody thought of it.
import { Arbitrary, codecOf, contracts, Effect, Schema, threadItem } from '../lib/load.mjs';
import { canonical } from '../lib/view.mjs';
import * as E from './entities.mjs';
import { Server, SYNCHRONIZED, fillCapabilities } from './server.mjs';
import { tame } from './random.mjs';
import { EACH } from './threadSessions.mjs';

const isBlank = (value) => value === undefined || value === null || Object.keys(canonical({ value })).length === 0;

/** A value for one field that is not empty. Some fields have none a generator finds (then the base value stays). */
function sampleField(schema, name, seed) {
  const one = Schema.Struct({ [name]: schema.fields[name] });
  const codec = codecOf(one);
  let values;
  try { values = Effect.runSync(Arbitrary.sampleEffect(Arbitrary.schema(one), { count: 250, seed, size: 4 })); } catch { return undefined; }
  for (const value of values) {
    const raw = tame(codec.encode(value))[name];
    if (isBlank(raw) || JSON.stringify(raw).length > 3000) continue;
    try { codec.encode(codec.decode(structuredClone({ [name]: raw }))); return raw; } catch { /* another one */ }
  }
  return undefined;
}

/** [base] with every field its schema has, as far as [decodes] still accepts the record. */
function fill(schema, base, seed, decodes) {
  const out = { ...base };
  for (const [index, name] of Object.keys(schema.fields).entries()) {
    if (!isBlank(out[name]) || name.endsWith('Omitted') || name === 'deferredWork') continue;
    const value = sampleField(schema, name, seed + index);
    if (value !== undefined && decodes({ ...out, [name]: value })) out[name] = value;
  }
  return out;
}

const ok = (run) => { try { run(); return true; } catch { return false; } };
const eventDecodes = (type) => (payload) => ok(() => threadItem.encode(threadItem.decode({ kind: 'event', sequence: 1,
  event: { id: 'e', threadId: E.THREAD, occurredAt: E.at(0), type, payload: structuredClone(payload) } })));

const schemaOf = (type) => contracts.OrchestrationV2DomainEvent.members.find((m) => ('literals' in m.fields.type ? m.fields.type.literals : [m.fields.type.literal]).includes(type)).fields.payload;

export async function allFieldsThread(rec) {
  const server = new Server();
  await rec.values_([server.snapshot(), SYNCHRONIZED]);
  const records = [
    ['thread.metadata-updated', E.thread()], ['run.updated', E.run('run-1')], ['run-attempt.updated', E.attempt('attempt-1', 'run-1')],
    ['node.updated', E.node('node-1')], ['subagent.updated', E.subagent('sub-1')], ['provider-session.updated', E.providerSession('ps-1', fillCapabilities)],
    ['provider-thread.updated', E.providerThread('pt-1')], ['provider-turn.updated', E.providerTurn('turn-1')],
    ['runtime-request.updated', E.request('request-1')], ['message.updated', E.message('message-1')],
    ['checkpoint-scope.created', E.checkpointScope('scope-1')], ['checkpoint.captured', E.checkpoint('checkpoint-1')],
    ['context-transfer.updated', E.transfer('transfer-1')],
  ];
  for (const [index, [type, base]] of records.entries()) {
    await rec.value(server.event(type, fill(schemaOf(type), base, 7000 + index * 100, eventDecodes(type))), EACH);
  }
  for (const [index, member] of contracts.OrchestrationV2TurnItem.members.entries()) {
    const type = member.fields.type.literal;
    const base = E.ITEM[type](`item-${type}`, { ordinal: index + 1 });
    await rec.value(server.event('turn-item.updated', fill(member, base, 20_000 + index * 100, eventDecodes('turn-item.updated'))), EACH);
  }
  rec.note('the server leaves long output out of the stream');
  await rec.value(server.event('turn-item.updated', E.ITEM.command_execution('item-command_execution', { ordinal: 9, output: undefined, outputOmitted: true })), EACH);
  await rec.value(server.event('turn-item.updated', E.ITEM.dynamic_tool('item-dynamic_tool', { ordinal: 26, output: undefined, outputOmitted: true })), EACH);
  await rec.value(server.event('turn-item.updated', E.ITEM.dynamic_tool('item-tool-2', { ordinal: 27, output: { ok: true, rows: [{ id: 1 }, null, false, ''] } })), EACH);
  rec.note('the same records in a snapshot, with and without the id table');
  await rec.value(server.snapshot(), EACH);
  await rec.value(server.snapshot({ compactIds: false, compactItems: false, dedupe: false }), EACH);
}

export async function allFieldsShell(rec) {
  const item = codecOf(contracts.OrchestrationV2ShellStreamItem);
  const decodes = (value) => ok(() => item.encode(item.decode(structuredClone(value))));
  const send = (value) => rec.value(JSON.stringify(item.encode(item.decode(value))), EACH);
  await send({ kind: 'snapshot', snapshot: { schemaVersion: 2, snapshotSequence: 10, threads: [], archivedThreads: [], projects: [] } });
  await rec.value(SYNCHRONIZED);
  const updated = (thread) => ({ kind: 'thread.updated', sequence: 11, location: 'active', thread });
  const row = fill(contracts.OrchestrationV2ThreadShell, E.shellThread('thread-all'), 40_000, (t) => decodes(updated(t)));
  await send(updated(row));
  await send({ ...updated({ ...row, latestRunCompletedAt: E.at(7), status: 'completed' }), sequence: 12 });
  const changed = (project) => ({ kind: 'project.updated', sequence: 13, project });
  await send(changed(fill(contracts.OrchestrationProjectShell, E.project('all'), 50_000, (p) => decodes(changed(p)))));
}
