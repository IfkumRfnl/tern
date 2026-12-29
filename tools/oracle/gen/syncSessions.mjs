// Thread sessions about the stream itself: holding, resuming, sequences, deletion, unknown types, windows and history.
import * as E from './entities.mjs';
import { Server, SYNCHRONIZED, rawEvent, rawUnchecked, row } from './server.mjs';
import { EACH, answer, opened, populated, queuedItem, queuedRun, tool, user } from './threadSessions.mjs';

const { ITEM } = E;
const title = (server, text) => server.event('thread.metadata-updated', E.thread({ title: text, updatedAt: E.at(server.sequence) }));

/** Twelve turns of a question, two tools and an answer; run n has the items 4n-3 to 4n. */
function longThread(turns = 12, over = {}) {
  const items = [];
  const runs = [];
  for (let n = 1; n <= turns; n++) {
    runs.push(E.run(`run-${n}`, { ordinal: n, status: n === turns ? 'running' : 'completed' }));
    const first = 4 * n - 3;
    items.push(user(first, { runId: `run-${n}` }), tool(first + 1, n), tool(first + 2, n), answer(first + 3, n));
  }
  return new Server({ runs, turnItems: items, ...over });
}

/** A value whose item or event T3 does not know. It is built from a known one, because T3's encoder refuses it. */
const futureItem = (sequence, over = {}) => rawUnchecked({ kind: 'event', sequence, event: { id: `event-${sequence}`, threadId: E.THREAD,
  occurredAt: E.at(sequence), type: 'turn-item.updated', payload: { ...ITEM.reasoning('item-future', { ordinal: 9 }), type: 'telepathy', ...over } } });
const futureEvent = (sequence, type, payload) => rawUnchecked({ kind: 'event', sequence, event: { id: `event-${sequence}`, threadId: E.THREAD,
  occurredAt: E.at(sequence), type, ...(payload === undefined ? {} : { payload }) } });

export const SYNC_SESSIONS = {
  'cold-open': async (rec) => {
    rec.note('nothing is visible before synchronized, then everything is, as one change');
    const server = longThread(2);
    rec.check();
    await rec.value(server.snapshot(), EACH);
    for (let i = 0; i < 3; i++) await rec.value(title(server, `Held ${i}`), EACH);
    await rec.value(futureEvent(server.sequence + 5, 'thread.levitated', {}), EACH);
    await rec.value(SYNCHRONIZED);
    server.sequence += 10;
    await rec.value(title(server, 'Live'), EACH);
    await rec.value(SYNCHRONIZED);
  },
  'resume-replay': async (rec) => {
    rec.note('a resume shows the old state until synchronized');
    const server = longThread(2);
    await opened(rec, server);
    await rec.value(title(server, 'Before'), EACH);
    await rec.resubscribe();
    rec.check();
    for (const text of ['One', 'Two', 'Three']) await rec.value(title(server, text), EACH);
    await rec.value(server.event('turn-item.updated', tool(20, 2)), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.value(title(server, 'After'), EACH);
  },
  'resume-nothing-new': async (rec) => {
    const server = longThread(1);
    await opened(rec, server);
    await rec.resubscribe();
    await rec.value(SYNCHRONIZED);
  },
  'resume-snapshot': async (rec) => {
    rec.note('the gap was too large: the server sends a snapshot, and events after it');
    const server = longThread(2);
    await opened(rec, server);
    for (let i = 0; i < 5; i++) title(server, `Missed ${i}`);
    server.event('turn-item.updated', tool(30, 2));
    await rec.resubscribe();
    await rec.value(server.snapshot(), EACH);
    await rec.value(title(server, 'Right after the snapshot'), EACH);
    await rec.value(SYNCHRONIZED);
  },
  'resume-abandoned': async (rec) => {
    rec.note('what an attempt held is dropped with it; the next one brings it again');
    const server = longThread(1);
    await opened(rec, server);
    const held = [title(server, 'A'), title(server, 'B')];
    await rec.resubscribe();
    await rec.values_(held, EACH);
    await rec.resubscribe();
    rec.check();
    await rec.late(held[0]);
    await rec.late(SYNCHRONIZED);
    await rec.values_([...held, title(server, 'C')], EACH);
    await rec.value(SYNCHRONIZED);
    await rec.late(title(server, 'From the ended stream'));
    await rec.value(title(server, 'D'), EACH);
  },
  'cold-abandoned': async (rec) => {
    const server = longThread(1);
    await rec.value(server.snapshot(), EACH);
    await rec.resubscribe();
    rec.check();
    await rec.value(server.snapshot(), EACH);
    await rec.value(SYNCHRONIZED);
  },
  'sequences': async (rec) => {
    rec.note('repeated, older and out-of-order sequences change nothing; gaps are normal');
    const server = longThread(1);
    await opened(rec, server);
    const first = title(server, 'First');
    const second = title(server, 'Second');
    const third = title(server, 'Third');
    await rec.value(first, EACH);
    await rec.value(first, EACH);
    await rec.value(third, EACH);
    await rec.value(second, EACH);
    await rec.value(third, EACH);
    await rec.value(rawEvent(1, 'thread.metadata-updated', E.thread({ title: 'Ancient' })), EACH);
    await rec.value(futureEvent(2, 'thread.levitated'), EACH);
    await rec.value(rawEvent(100, 'thread.metadata-updated', E.thread({ title: 'At the snapshot' })), EACH);
    await rec.value(rawEvent(9_007_199_254_740_000, 'thread.metadata-updated', E.thread({ title: 'A large sequence' })), EACH);
  },
  'other-thread': async (rec) => {
    rec.note('an event of another thread advances the cursor and changes nothing');
    const server = longThread(1);
    await opened(rec, server);
    await rec.value(rawEvent(200, 'thread.metadata-updated', E.thread({ id: 'thread-other', title: 'Other' }), { threadId: 'thread-other' }), EACH);
    await rec.value(rawEvent(201, 'turn-item.updated', user(90, { threadId: 'thread-other' }), { threadId: 'thread-other' }), EACH);
  },
  'live-snapshot': async (rec) => {
    rec.note('a snapshot on a live stream replaces everything, and resets the cursor, even to a lower sequence');
    const server = longThread(2);
    await opened(rec, server);
    const older = server.snapshot();
    for (let i = 0; i < 4; i++) await rec.value(title(server, `Live ${i}`));
    await rec.value(older, EACH);
    await rec.value(rawEvent(103, 'thread.metadata-updated', E.thread({ title: 'After the reset' })), EACH);
    await rec.value(longThread(1).snapshot({ history: false }), EACH);
  },
  'events-first': async (rec) => {
    rec.note('events before any snapshot advance the cursor and change nothing');
    const server = longThread(1);
    await rec.value(title(server, 'No state yet'), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.value(title(server, 'Still none'), EACH);
    await rec.value(server.snapshot(), EACH);
    await rec.value(title(server, 'Now'), EACH);
  },
  deleted: async (rec) => {
    const server = longThread(1);
    await opened(rec, server);
    await rec.value(server.event('thread.deleted', E.thread({ deletedAt: E.at(300) })), EACH);
    await rec.value(title(server, 'After deletion'), EACH);
    await rec.value(futureEvent(server.sequence + 1, 'thread.levitated'), EACH);
    await rec.value(SYNCHRONIZED);
    await rec.history(server.page(0, 2));
    await rec.resubscribe();
    rec.check();
  },
  'deleted-in-replay': async (rec) => {
    const server = longThread(1);
    await opened(rec, server);
    await rec.resubscribe();
    await rec.value(title(server, 'Held'), EACH);
    await rec.value(server.event('thread.deleted', E.thread({ deletedAt: E.at(300) })), EACH);
    await rec.value(title(server, 'After'), EACH);
    await rec.value(SYNCHRONIZED);
  },
  unknown: async (rec) => {
    const server = longThread(1);
    await opened(rec, server);
    rec.note('unknown event and item types advance the cursor and change nothing else');
    await rec.value(futureEvent(200, 'thread.levitated', { any: ['thing', { id: 3 }] }), EACH);
    await rec.value(futureEvent(201, 'cosmic.ray', null), EACH);
    await rec.value(futureEvent(202, 'cosmic.ray'), EACH);
    await rec.value(futureItem(203), EACH);
    await rec.value(futureItem(204, { id: 'item-1' }), EACH);
    await rec.value(futureEvent(204, 'thread.levitated'), EACH);
    rec.note('unknown keys in known records are ignored, at every level');
    const known = JSON.parse(rawEvent(205, 'turn-item.updated', user(20, { runId: 'run-1' })));
    known.extra = 1; known.event.extra = { a: [1] }; known.event.payload.extra = { id: 'x', threadId: 9 }; known.event.payload.modelSwitch = { ...known.event.payload.modelSwitch, future: true };
    await rec.value(rawUnchecked(known), EACH);
  },
  'unknown-in-snapshot': async (rec) => {
    rec.note('unknown item types in a snapshot are left out of the items and of the rows; unknown keys are ignored');
    const server = longThread(2);
    const raw = JSON.parse(server.snapshot({ compactIds: false, compactItems: false }));
    const future = { ...ITEM.reasoning('item-future', { ordinal: 3 }), type: 'telepathy' };
    raw.projection.turnItems.splice(1, 0, future);
    raw.projection.visibleTurnItems.splice(2, 0, row(future, { position: 2 }));
    raw.projection.extra = [{ id: 'x' }]; raw.projection.thread.extra = { deep: true }; raw.extra = 1;
    await rec.value(rawUnchecked(raw));
    await rec.value(SYNCHRONIZED);
    await rec.value(server.event('turn-item.updated', tool(30, 2)), EACH);
    rec.note('the same with compact items, where the rows bring the items back');
    const compact = JSON.parse(server.snapshot({ compactIds: false }));
    compact.projection.visibleTurnItems.splice(1, 0, row(future, { position: 1 }));
    await rec.value(rawUnchecked(compact), EACH);
  },
  'window': async (rec) => {
    rec.note('a bounded window: items older than it are dropped, items of unfinished runs are not');
    const server = longThread();
    await opened(rec, server, { last: 8 });
    await rec.value(server.event('turn-item.updated', tool(6, 2, { title: 'Outside the window' })), EACH);
    await rec.value(server.event('turn-item.updated', tool(2, null)), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.system_notice('item-notice', { ordinal: 60, runId: null })), EACH);
    await rec.value(server.event('turn-item.updated', tool(61, 12)), EACH);
    await rec.value(server.event('run.created', queuedRun({ ordinal: 13 })), EACH);
    await rec.value(server.event('turn-item.updated', queuedItem({ ordinal: 62 })), EACH);
    await rec.value(server.event('turn-item.updated', user(70, { runId: 'run-12', inputIntent: 'steer' })), EACH);
    await rec.value(server.event('run.updated', queuedRun({ ordinal: 13, status: 'running', startedAt: E.at(80) })), EACH);
    await rec.value(server.event('turn-item.updated', tool(63, 'q', { runId: 'run-q' })), EACH);
    rec.note('a late item of a finished run whose earlier items are loaded is kept, of an unloaded run dropped');
    await rec.value(server.event('turn-item.updated', tool(64, 11)), EACH);
    await rec.value(server.event('turn-item.updated', tool(65, 3)), EACH);
    await rec.value(server.event('turn-item.updated', tool(71, 3)), EACH);
    await rec.value(server.event('run.updated', E.run('run-11', { ordinal: 11, status: 'rolled_back' })), EACH);
  },
  'window-full': async (rec) => {
    rec.note('a snapshot without history fields is a full timeline: nothing is dropped');
    const server = longThread(3);
    await opened(rec, server, { history: false });
    await rec.value(server.event('turn-item.updated', tool(0, 1)), EACH);
    await rec.value(server.event('turn-item.updated', tool(1, null, { id: 'item-x' })), EACH);
  },
  'history': async (rec) => {
    const server = longThread();
    const total = 48;
    await opened(rec, server, { last: 12 });
    await rec.value(server.event('turn-item.updated', tool(60, 12)), EACH);
    rec.note('a page, an overlapping page, events between, the last page');
    await rec.history(server.page(total - 24, total - 12));
    await rec.value(server.event('turn-item.updated', tool(30, 8, { title: 'Now loaded' })), EACH);
    await rec.history(server.page(total - 40, total - 20));
    await rec.value(server.event('turn-item.updated', tool(5, 2, { title: 'Not loaded' })), EACH);
    await rec.history(server.page(0, total - 40));
    rec.note('the timeline is complete: nothing is dropped any more');
    await rec.value(server.event('turn-item.updated', tool(1, null, { id: 'item-late', ordinal: 1 })), EACH);
    await rec.history(server.page(0, 4));
  },
  'history-hidden': async (rec) => {
    rec.note('a page never brings back rolled back or hidden rows; request cards kept outside the window are shown by it');
    const card = ITEM.user_input_request('item-card', { ordinal: 6, runId: 'run-2', status: 'waiting' });
    const held = queuedItem({ ordinal: 7 });
    const server = longThread(6);
    server.event('run.created', queuedRun({ ordinal: 20 }));
    server.event('turn-item.updated', card);
    server.event('turn-item.updated', held);
    const rows = server.projection.visibleTurnItems;
    await rec.value(server.snapshot({ last: 6 }));
    await rec.value(SYNCHRONIZED);
    await rec.value(server.event('run.updated', E.run('run-1', { ordinal: 1, status: 'rolled_back' })), EACH);
    const held2 = server.decodeRows([row(held)]);
    await rec.history(server.page(0, 0, { rows: [...rows.slice(0, 5), ...held2, ...rows.slice(5, 14)], nextCursor: 'cursor-more' }));
    await rec.value(server.event('run.updated', queuedRun({ ordinal: 20, status: 'running', startedAt: E.at(90) })), EACH);
    await rec.history(server.page(0, 0, { rows: server.decodeRows([row({ ...card, status: 'completed' })]) }));
  },
  'history-subagents': async (rec) => {
    const server = longThread(4, { subagents: [E.subagent('sub-1', { runId: 'run-4', progress: 'Held' })] });
    await opened(rec, server, { last: 4 });
    const older = server.decodeSubagents([E.subagent('sub-0', { runId: 'run-1', status: 'completed', result: 'Old' }), E.subagent('sub-1', { progress: 'Older copy' })]);
    await rec.history(server.page(0, 12, { subagents: older }));
  },
  'history-unknown': async (rec) => {
    const server = longThread(4);
    await opened(rec, server, { last: 4 });
    const page = JSON.parse(server.page(0, 12, { compactIds: false }));
    page.items.splice(2, 0, row({ ...ITEM.reasoning('item-future', { ordinal: 3 }), type: 'telepathy' }, { position: 2 }));
    page.extra = true;
    await rec.history(rawUnchecked(page));
    await rec.value(server.event('turn-item.updated', tool(2, 1, { title: 'After' })), EACH);
  },
  'history-inherited': async (rec) => {
    const server = longThread(3, { thread: E.thread({ forkedFrom: { type: 'run', threadId: 'thread-source', runId: 'run-source' } }) });
    await opened(rec, server, { last: 4 });
    const inherited = server.decodeRows([user(1, { threadId: 'thread-source' }), answer(2, 1, { threadId: 'thread-source' })].map((item) => row(item, { visibility: 'inherited' })));
    await rec.history(server.page(0, 0, { rows: [...inherited, ...server.projection.visibleTurnItems.slice(0, 6)], nextCursor: null }));
  },
  'work-pages': async (rec) => {
    rec.note('collapsed work: pages load the items behind one row, in order, until the cursor ends');
    const work = [3, 4, 5, 6].map((n) => tool(n, 1));
    const anchor = { ...tool(2, 1), deferredWork: { cursor: 'work-1', itemCount: 4, lastOrdinal: 6 } };
    const server = new Server({ runs: [E.run('run-1', { status: 'completed' })], turnItems: [user(1), anchor, answer(9, 1)] });
    await opened(rec, server);
    const rows = server.decodeRows(work.map((item) => row(item)));
    await rec.work('item-2', server.page(0, 0, { rows: rows.slice(2), nextCursor: 'work-2' }));
    await rec.value(server.event('turn-item.updated', tool(2, 1, { title: 'Anchor changed' })), EACH);
    await rec.work('item-2', server.page(0, 0, { rows: [...rows.slice(0, 2), ...server.decodeRows([row(tool(8, 1)), row(tool(1, 1, { id: 'item-before', ordinal: 1 }))])], nextCursor: null }));
    await rec.work('item-2', server.page(0, 0, { rows: rows.slice(0, 1), nextCursor: null }));
  },
  populated: async (rec) => {
    rec.note('a snapshot of every record, then a second, different one');
    await opened(rec, new Server(populated()));
    await rec.value(new Server({ ...populated(), messages: [], subagents: [], plans: [], runtimeRequests: [], providerSessions: [] }, 300).snapshot(), EACH);
  },
};
