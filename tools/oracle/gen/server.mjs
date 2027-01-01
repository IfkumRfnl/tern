// A small stand-in for the server side of one thread stream. It keeps the full projection with T3's own reducer and
// writes wire values with T3's own encoders and T3's own server-side compactions. It computes no expected value.
import { Arbitrary, bodies, bounded, codecOf, contracts, Effect, historyPageCodec, projectionCodec, reducer, threadItem } from '../lib/load.mjs';
import * as E from './entities.mjs';

export const EVENT_TYPES = contracts.OrchestrationV2DomainEvent.members.flatMap((m) => ('literals' in m.fields.type ? m.fields.type.literals : [m.fields.type.literal]));
export const ITEM_TYPES = contracts.OrchestrationV2TurnItem.members.map((m) => m.fields.type.literal);

const CAPABILITIES = codecOf(contracts.OrchestrationV2ProviderCapabilities);
const [sampledCapabilities] = await Effect.runPromise(Arbitrary.sampleEffect(Arbitrary.schema(contracts.OrchestrationV2ProviderCapabilities), { count: 1, seed: 3 }));
const merge = (into, over) => Object.fromEntries([...new Set([...Object.keys(into), ...Object.keys(over)])].map((key) => {
  const value = over[key];
  return [key, value === undefined ? into[key] : typeof value === 'object' && value !== null ? merge(into[key] ?? {}, value) : value];
}));
/** A capability record with every flag its schema requires; the values named in [partial] win. */
export const fillCapabilities = (partial) => merge(CAPABILITIES.encode(sampledCapabilities), partial);

const EMPTY = { runs: [], attempts: [], nodes: [], subagents: [], providerSessions: [], providerThreads: [], providerTurns: [],
  runtimeRequests: [], messages: [], plans: [], turnItems: [], checkpointScopes: [], checkpoints: [], contextHandoffs: [],
  contextTransfers: [], visibleTurnItems: [] };

/** A row of the visible timeline for an item, in wire form. */
export const row = (item, over = {}) => ({ position: 0, visibility: 'local', sourceThreadId: item.threadId, sourceItemId: item.id, item, ...over });
const numbered = (rows) => rows.map((r, position) => ({ ...r, position }));

export const rawEvent = (sequence, type, payload, over = {}) => JSON.stringify(threadItem.encode(threadItem.decode({ kind: 'event', sequence,
  event: { id: `event-${sequence}`, threadId: E.THREAD, occurredAt: E.at(sequence), type, payload, ...over } })));

export const SYNCHRONIZED = '{"kind":"synchronized"}';

/** Wire text of an item T3's encoder would refuse (a type it does not know). Only for the unknown-type sessions. */
export const rawUnchecked = (value) => JSON.stringify(value);

export class Server {
  constructor(parts = {}, sequence = 100) {
    const visible = parts.visibleTurnItems ?? (parts.turnItems ?? []).map((item) => row(item));
    const decoded = projectionCodec.decode({ ...EMPTY, thread: E.thread(), updatedAt: E.at(sequence), ...parts, visibleTurnItems: numbered(visible) });
    // A row and its item are one object, as on a real server: T3 tells by identity which items a snapshot can leave out.
    const shown = new Map(decoded.visibleTurnItems.filter((r) => r.sourceThreadId === decoded.thread.id).map((r) => [r.item.id, r.item]));
    this.projection = { ...decoded, turnItems: decoded.turnItems.map((item) => shown.get(item.id) ?? item) };
    this.sequence = sequence;
  }

  /** Applies an event and returns its wire text. Sequences have gaps, as they do on a real server. */
  event(type, given, { over, gap = 1 + (this.sequence % 3), dedupe = false } = {}) {
    const payload = JSON.parse(JSON.stringify(given)); // drops what is undefined
    this.sequence += gap;
    const decoded = threadItem.decode({ kind: 'event', sequence: this.sequence,
      event: { id: `event-${this.sequence}`, threadId: E.THREAD, occurredAt: E.at(this.sequence), type, payload, ...over } });
    const before = this.projection;
    this.projection = reducer.applyOrchestrationV2ProjectionEvent(before, decoded.event);
    return JSON.stringify(threadItem.encode(dedupe ? { ...decoded, event: this.#dedupe(decoded.event, before) } : decoded));
  }

  #dedupe(event, before) {
    if (event.type === 'subagent.updated') return { ...event, payload: bodies.dedupeSubagentBodies(event.payload, before.subagents.find((s) => s.id === event.payload.id)) };
    if (event.type !== 'turn-item.updated') return event;
    return { ...event, payload: bodies.dedupeTurnItemBodies(event.payload, {
      messageText: (id) => before.messages.find((m) => m.id === id)?.text,
      checkpointFiles: (id) => before.checkpoints.find((c) => c.id === id)?.files,
      subagent: (id) => before.subagents.find((s) => s.id === id) }) };
  }

  /** The official flags are the default. `last` rows make a bounded window with a history cursor. */
  snapshot({ last, compactItems = true, compactIds = true, dedupe = true, history = true, hidden = true } = {}) {
    const rows = this.projection.visibleTurnItems;
    const cut = last === undefined ? 0 : Math.max(0, rows.length - last);
    const window = rows.slice(cut).map((r, position) => ({ ...r, position }));
    const shown = new Set(window.map((r) => r.item));
    const visible = new Set(rows.map((r) => r.item));
    const rest = hidden ? this.projection.turnItems.filter((item) => !visible.has(item)) : [];
    let projection = { ...this.projection, visibleTurnItems: window,
      turnItems: [...window.filter((r) => r.visibility === 'local').map((r) => r.item), ...rest.filter((item) => !shown.has(item))] };
    if (dedupe) projection = bodies.dedupeSnapshotBodies(projection);
    const omitted = compactItems ? bounded.omitLocalVisibleTurnItems(projection) : null;
    const local = window.filter((r) => r.visibility === 'local');
    return JSON.stringify(threadItem.encode({ kind: 'snapshot', snapshotSequence: this.sequence, projection: omitted ?? projection,
      ...(history ? { historyCursor: cut === 0 ? null : `cursor-${cut}`, hasMoreHistory: cut > 0,
        latestLocalTurnOrdinal: local.length === 0 ? null : Math.max(...local.map((r) => r.item.ordinal)) } : {}),
      ...(omitted === null ? {} : { turnItemsOmitLocalVisible: true }),
      ...(compactIds ? { idTable: true } : {}) }));
  }

  /** Rows [from, to) of the full timeline as a history page. */
  page(from, to, { subagents, compactIds = true, nextCursor = from === 0 ? null : `cursor-${from}`, rows } = {}) {
    const items = rows ?? this.projection.visibleTurnItems.slice(from, to);
    return JSON.stringify(historyPageCodec.encode({ snapshotSequence: this.sequence, items, nextCursor, hasMoreHistory: nextCursor !== null,
      ...(subagents === undefined ? {} : { subagents }), ...(compactIds ? { idTable: true } : {}) }));
  }

  decodeRows(rows) { return projectionCodec.decode({ ...EMPTY, thread: E.thread(), updatedAt: E.at(0), visibleTurnItems: numbered(rows) }).visibleTurnItems; }

  decodeSubagents(list) { return projectionCodec.decode({ ...EMPTY, thread: E.thread(), updatedAt: E.at(0), subagents: list }).subagents; }
}
