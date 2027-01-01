// Runs T3's own decoder and thread reducer (at T3_REF, staged by setup.ps1) and prints canonical JSON.
//   node run.mjs session <recording.jsonl>     final projection of every thread subscription in a recording
//   node run.mjs items <recording.jsonl>       what T3's codec makes of every thread stream item, re-encoded
//   node run.mjs snapshot <snapshot.json>      decodes one snapshot (a generated fixture) and prints its shape
//   node run.mjs fields - [output]             field names of T3's schemas
// A last argument names an output file: use it on Windows, where a shell redirect can re-encode the text.
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { stage, T3_REF } from './lib/ref.mjs';

const load = (path) => import(pathToFileURL(join(stage, path)).href);

const contracts = { ...await load('contracts/src/baseSchemas.ts'), ...await load('contracts/src/orchestrationProject.ts'), ...await load('contracts/src/orchestrationV2.ts') };
const { applyOrchestrationV2ProjectionEvent } = await load('client-runtime/src/state/orchestrationV2Projection.ts');
const { boundedSnapshotProjection } = await load('shared/src/orchestrationV2BoundedSnapshot.ts');
const Schema = await import(pathToFileURL(join(stage, 'contracts/node_modules/effect/dist/Schema.js')).href);

const itemCodec = Schema.toCodecJson(contracts.OrchestrationV2ThreadStreamItem);
const decodeItem = Schema.decodeUnknownSync(itemCodec);
const encodeItem = Schema.encodeUnknownSync(itemCodec);
const encodeProjection = Schema.encodeUnknownSync(Schema.toCodecJson(contracts.OrchestrationV2ThreadProjection));

/** Keys sorted at every level, so the text is the same whatever order the server or the reducer used. */
export function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value === null || typeof value !== 'object') return value;
  const out = {};
  for (const key of Object.keys(value).sort()) if (value[key] !== undefined) out[key] = canonical(value[key]);
  return out;
}

/** Thread stream values of a recording, grouped by subscription, in wire order. */
function subscriptions(file) {
  const open = new Map();
  for (const line of readFileSync(file, 'utf8').split('\n')) {
    if (line === '') continue;
    const entry = JSON.parse(line);
    if (entry.dir === undefined) continue;
    const frame = JSON.parse(entry.text);
    const key = `${entry.s}/${frame.id ?? frame.requestId}`;
    if (entry.dir === '>' && frame._tag === 'Request' && frame.tag === 'orchestration.subscribeThread') {
      open.set(key, { socket: entry.s, requestId: frame.id, input: frame.payload, values: [] });
    } else if (entry.dir === '<' && frame._tag === 'Chunk') open.get(key)?.values.push(...frame.values);
  }
  return [...open.values()];
}

/** The client's state handling of threads.ts applyEvents, without the parts that only concern caching. */
function replay(sub) {
  const state = { projection: null, cursor: sub.input.afterSequence ?? -1, deleted: false, more: false, historyCursor: null, watermark: null };
  let unknown = 0;
  for (const raw of sub.values) {
    const item = decodeItem(structuredClone(raw));
    if (item.kind === 'snapshot') {
      state.projection = boundedSnapshotProjection(item);
      state.cursor = item.snapshotSequence;
      state.more = item.hasMoreHistory === true;
      state.historyCursor = item.historyCursor ?? null;
      state.watermark = item.latestLocalTurnOrdinal ?? null;
    } else if (item.kind === 'event' || item.kind === 'unknown-event') {
      if (item.sequence <= state.cursor) continue;
      state.cursor = item.sequence;
      if (item.kind === 'unknown-event') { unknown++; continue; }
      if (state.deleted || state.projection === null) continue;
      if (item.event.type === 'thread.deleted') { state.deleted = true; continue; }
      const partial = state.more || state.historyCursor !== null;
      const next = applyOrchestrationV2ProjectionEvent(state.projection, item.event,
        partial ? { partialTimeline: true, latestLocalTurnOrdinal: state.watermark } : undefined);
      if (next === null) continue;
      state.projection = next;
      if (partial && item.event.type === 'turn-item.updated') {
        const ordinal = item.event.payload.ordinal;
        if (state.watermark === null || ordinal > state.watermark) state.watermark = ordinal;
      }
    }
  }
  return { threadId: sub.input.threadId, resumedFrom: sub.input.afterSequence ?? null, cursor: state.cursor, deleted: state.deleted, unknownEvents: unknown,
    projection: state.projection === null ? null : encodeProjection(state.projection) };
}

function decodedItems(sub) {
  return sub.values.map((raw) => {
    const item = decodeItem(structuredClone(raw));
    return item.kind === 'unknown-event' ? item : encodeItem(item);
  });
}

/** Field names of T3's schemas, so a misspelt or renamed field on our side is noticed even when no recording has it. */
function fieldNames() {
  const keys = (schema) => Object.keys(schema.fields);
  const items = {};
  for (const member of contracts.OrchestrationV2TurnItem.members) items[member.fields.type.literal] = keys(member);
  const plan = new Set(contracts.OrchestrationV2PlanArtifact.members.flatMap(keys));
  return { items, plan: [...plan], projection: keys(contracts.OrchestrationV2ThreadProjection), thread: keys(contracts.OrchestrationV2AppThread),
    run: keys(contracts.OrchestrationV2Run), message: keys(contracts.OrchestrationV2ConversationMessage), runtimeRequest: keys(contracts.OrchestrationV2RuntimeRequest),
    subagent: keys(contracts.OrchestrationV2Subagent), checkpoint: keys(contracts.OrchestrationV2Checkpoint), row: keys(contracts.OrchestrationV2ProjectedTurnItem),
    shellThread: keys(contracts.OrchestrationV2ThreadShell), shellProject: keys(contracts.OrchestrationProjectShell), shellSnapshot: keys(contracts.OrchestrationV2ShellSnapshot) };
}

const [mode, file, output] = process.argv.slice(2);
let result;
if (mode === 'session') result = { t3Ref: T3_REF, subscriptions: subscriptions(file).map(replay) };
else if (mode === 'items') result = subscriptions(file).map((sub) => ({ threadId: sub.input.threadId, items: decodedItems(sub) }));
else if (mode === 'snapshot') {
  const item = decodeItem(JSON.parse(readFileSync(file, 'utf8')));
  const projection = boundedSnapshotProjection(item);
  const types = {};
  for (const i of projection.turnItems) types[i.type] = (types[i.type] ?? 0) + 1;
  result = { decoded: true, snapshotSequence: item.snapshotSequence, turnItems: projection.turnItems.length, rows: projection.visibleTurnItems.length, messages: projection.messages.length, runs: projection.runs.length, types };
} else if (mode === 'fields') result = fieldNames();
else {
  console.error('usage: run.mjs session|items|snapshot|fields <file> [output]');
  process.exit(64);
}
const text = JSON.stringify(canonical(result)) + '\n';
if (output === undefined) process.stdout.write(text);
else writeFileSync(output, text);
