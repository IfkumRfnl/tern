// Thread sessions written by hand: which values arrive, in which order. What they must lead to is T3's answer.
import { contracts } from '../lib/load.mjs';
import * as E from './entities.mjs';
import { EVENT_TYPES, ITEM_TYPES, Server, SYNCHRONIZED, fillCapabilities, rawEvent, rawUnchecked, row } from './server.mjs';

const { ITEM } = E;
const EACH = { check: true };
const opened = async (rec, server, options) => { await rec.values_([server.snapshot(options), SYNCHRONIZED]); };
const user = (n, over = {}) => ITEM.user_message(`item-${n}`, { ordinal: n, runId: `run-${n}`, text: `Question ${n}`, attachments: [], ...over });
const answer = (n, run, over = {}) => ITEM.assistant_message(`item-${n}`, { ordinal: n, runId: `run-${run}`, text: `Answer ${n}`, attachments: [], ...over });
const tool = (n, run, over = {}) => ITEM.command_execution(`item-${n}`, { ordinal: n, runId: run === null ? null : `run-${run}`, ...over });

const populated = () => ({
  thread: E.thread({ activeProviderThreadId: 'pt-1' }),
  runs: [E.run('run-1', { status: 'completed', completedAt: E.at(9) }), E.run('run-2', { ordinal: 2 })],
  attempts: [E.attempt('attempt-1', 'run-1'), E.attempt('attempt-2', 'run-2')], nodes: [E.node('node-1', { runId: 'run-1' })],
  subagents: [E.subagent('sub-1')], providerSessions: [E.providerSession('ps-1', fillCapabilities)], providerThreads: [E.providerThread('pt-1')],
  providerTurns: [E.providerTurn('turn-1', { tokenUsage: E.tokenUsage() })], runtimeRequests: [E.request('request-approval')],
  messages: [E.message('message-1'), E.message('message-2', { role: 'assistant', createdBy: 'agent', creationSource: 'provider' })],
  plans: [E.plan('plan-1')], turnItems: [user(1), answer(2, 1), user(3, { runId: 'run-2' })],
  checkpointScopes: [E.checkpointScope('scope-1')], checkpoints: [E.checkpoint('checkpoint-1')], contextHandoffs: [E.handoff('handoff-1')],
  contextTransfers: [E.transfer('transfer-1')],
});

/** What each event carries. Thread events carry the whole thread, changed in the way their name says. */
function eventPayload(type) {
  const thread = (over) => E.thread({ activeProviderThreadId: 'pt-1', updatedAt: E.at(500), title: `After ${type}`, ...over });
  const special = {
    'thread.archived': { archivedAt: E.at(501) }, 'thread.settled': { settledOverride: 'settled', settledAt: E.at(501) },
    'thread.unsettled': { settledOverride: 'active', unsettledAt: E.at(502) }, 'thread.snoozed': { snoozedUntil: E.at(900), snoozedAt: E.at(501) },
    'thread.pinned': { pinnedAt: E.at(501), pinOrderKey: 'a0' }, 'thread.pin-reordered': { pinnedAt: E.at(501), pinOrderKey: 'a1' },
    'thread.active-reordered': { activeOrderKey: 'b0' }, 'thread.auto-settle-set': { autoSettleDisabledAt: E.at(501) },
    'thread.tags-updated': { tags: ['one', 'two'] }, 'thread.visited': { lastVisitedAt: E.at(501) }, 'thread.metadata-updated': { branch: 'feature/x', worktreePath: '/wt' },
    'thread.runtime-mode-updated': { runtimeMode: 'full-access' }, 'thread.interaction-mode-updated': { interactionMode: 'plan' },
    'thread.model-selection-updated': { modelSelection: E.OTHER_SELECTION }, 'thread.provider-switched': { providerInstanceId: 'ternOther', modelSelection: E.OTHER_SELECTION },
    'thread.guest-share-updated': { guestShare: { id: 'share-1', host: 'x.example.invalid', createdAt: E.at(1), expiresAt: E.at(99), guestName: 'G',
      messages: [{ id: 'guest-1', text: 'Hi', status: 'pending', submittedAt: E.at(2) }] } },
  };
  const other = {
    'thread.visit-recorded': { lastVisitedAt: E.at(600), opens: { openedAt: 5, score: 1.5, picks: [] } },
    'run.created': E.run('run-3', { ordinal: 3, status: 'queued', queuePosition: 1, startedAt: null }),
    'run.updated': E.run('run-3', { ordinal: 3, status: 'completed', completedAt: E.at(30), checkpointId: 'checkpoint-1' }),
    'run.background-work-cancelled': { runId: 'run-3', restartCancelledBackgroundWork: [{ kind: 'shell', label: 'Server', id: 'w1' }] },
    'run.output-submitted': { runId: 'run-3', output: { value: { ok: true, n: 2 }, submittedAt: E.at(31) } },
    'run-attempt.created': E.attempt('attempt-3', 'run-3', { status: 'pending' }),
    'run-attempt.updated': E.attempt('attempt-3', 'run-3', { status: 'completed', completedAt: E.at(32) }),
    'node.updated': E.node('node-2', { runId: 'run-3', parentNodeId: 'node-1', rootNodeId: 'node-1', kind: 'subagent', status: 'completed' }),
    'subagent.updated': E.subagent('sub-2', { status: 'completed', result: 'Found it', completedAt: E.at(33), progress: 'done', runId: null }),
    'provider-session.attached': E.providerSession('ps-2', fillCapabilities, { providerInstanceId: 'ternOther', startupPhase: 'plugins', startupPhaseThreadId: E.THREAD }),
    'provider-session.updated': E.providerSession('ps-2', fillCapabilities, { status: 'error', lastError: 'broke' }),
    'provider-session.detached': { providerSessionId: 'ps-2', detachedAt: E.at(34), reason: 'idle' },
    'provider-thread.updated': E.providerThread('pt-2', { status: 'idle', pendingBackgroundTasks: [], goal: null }),
    'provider-turn.updated': E.providerTurn('turn-2', { providerThreadId: 'pt-2', ordinal: 2, tokenUsage: E.tokenUsage({ usedTokens: 7 }) }),
    'runtime-request.updated': E.request('request-approval', { status: 'resolved', resolvedAt: E.at(35), decision: 'accept', feedback: 'fine', answers: { q: 'a' } }),
    'message.updated': E.message('message-3', { role: 'assistant', text: 'Streaming te', streaming: true }),
    'plan.updated': E.plan('plan-1', { status: 'completed' }),
    'turn-item.updated': answer(4, 2, { streaming: true, status: 'running' }),
    'checkpoint-scope.created': E.checkpointScope('scope-2', { parentScopeId: 'scope-1', kind: 'manual', label: 'Docs', repositoryPath: '/work/docs' }),
    'checkpoint.captured': E.checkpoint('checkpoint-2', { ordinalWithinScope: 2, appRunOrdinal: 2, runId: 'run-2', filesTotal: { count: 2, additions: 12, deletions: 1 } }),
    'checkpoint.rollback-requested': { scopeId: 'scope-1', checkpointId: 'checkpoint-1', requestedAt: E.at(36) },
    'context-handoff.updated': E.handoff('handoff-2', { status: 'pending' }),
    'context-transfer.created': E.transfer('transfer-2', { type: 'subagent_spawn' }),
    'context-transfer.updated': E.transfer('transfer-2', { type: 'subagent_spawn', status: 'consumed', consumedAt: E.at(37),
      resolution: { strategy: 'portable_context', contextHandoffId: 'handoff-2' } }),
  };
  return other[type] ?? thread(special[type]);
}

/** Needs a function that is not in the checkout. */
export const UNCOVERED_EVENTS = ['thread.pull-request-link-updated'];

const queuedRun = (over = {}) => E.run('run-q', { ordinal: 5, status: 'queued', startedAt: null, queuePosition: 1, ...over });
const queuedItem = (over = {}) => ITEM.user_message('item-q', { ordinal: 5, runId: 'run-q', inputIntent: 'queued_turn', text: 'Queued', attachments: [], ...over });

export const THREAD_SESSIONS = {
  'every-event': async (rec) => {
    const server = new Server(populated());
    await opened(rec, server);
    for (const type of EVENT_TYPES) {
      if (UNCOVERED_EVENTS.includes(type) || type === 'thread.deleted') continue;
      await rec.value(server.event(type, eventPayload(type)), EACH);
    }
    await rec.value(server.event('thread.deleted', E.thread({ deletedAt: E.at(700) })), EACH);
  },
  'every-item-event': async (rec) => {
    const server = new Server({ runs: [E.run('run-1')] });
    await opened(rec, server);
    let ordinal = 0;
    for (const type of ITEM_TYPES) {
      ordinal++;
      await rec.value(server.event('turn-item.updated', ITEM[type](`item-${type}`, { ordinal, status: 'running', completedAt: null })), EACH);
      await rec.value(server.event('turn-item.updated', ITEM[type](`item-${type}`, { ordinal, status: 'completed', title: 'Done', updatedAt: E.at(40) })), EACH);
    }
  },
  'every-item-snapshot': async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], turnItems: ITEM_TYPES.map((type, i) => ITEM[type](`item-${type}`, { ordinal: i + 1 })) });
    await opened(rec, server);
  },
  subagents: async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], subagents: [E.subagent('sub-1', { result: 'R1', status: 'completed' })],
      turnItems: [ITEM.subagent('item-s1', { subagentId: 'sub-1', prompt: 'Prompt of sub-1', result: 'R1' })] });
    await opened(rec, server);
    const workflow = { name: 'Audit', phases: [{ index: 0, title: 'Scan' }], agents: [{ index: 0, label: 'a', state: 'running', phaseIndex: 0, totalTokens: 12 }], totalTokens: 12 };
    const events = [
      ['subagent.updated', E.subagent('sub-2', { workflow })],
      ['turn-item.updated', ITEM.subagent('item-s2', { subagentId: 'sub-2', ordinal: 2, prompt: 'Prompt of sub-2', status: 'running' })],
      ['subagent.updated', E.subagent('sub-2', { workflow, progress: 'Working', updatedAt: E.at(50) })],
      ['subagent.updated', E.subagent('sub-2', { status: 'completed', result: 'R2', updatedAt: E.at(51) })],
      ['turn-item.updated', ITEM.subagent('item-s2', { subagentId: 'sub-2', ordinal: 2, prompt: 'Prompt of sub-2', result: 'R2' })],
      ['subagent.updated', E.subagent('sub-2', { status: 'completed', result: 'R2', updatedAt: E.at(52), progress: 'Again' })],
      ['subagent.updated', E.subagent('sub-1', { result: 'R1', status: 'completed', prompt: 'Changed prompt', updatedAt: E.at(53) })],
    ];
    for (const [type, payload] of events) await rec.value(server.event(type, payload, { dedupe: true }), EACH);
    rec.note('bodies marked as omitted whose record is not there stay empty, and a marked record does not restore another');
    await rec.value(rawEvent(900, 'turn-item.updated', ITEM.subagent('item-s3', { subagentId: 'sub-missing', ordinal: 3, prompt: '', promptOmitted: true, resultOmitted: true })), EACH);
    await rec.value(rawEvent(901, 'subagent.updated', E.subagent('sub-missing', { prompt: '', promptOmitted: true })), EACH);
    await rec.value(rawEvent(902, 'subagent.updated', E.subagent('sub-missing', { prompt: '', promptOmitted: true, updatedAt: E.at(60) })), EACH);
  },
  'deduped-events': async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], messages: [E.message('item-1-message', { text: 'Text of item-1-message' })], turnItems: [ITEM.user_message('item-1')] });
    await opened(rec, server);
    await rec.value(server.event('message.updated', E.message('item-2-message', { role: 'assistant', text: 'Half', streaming: true })), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.assistant_message('item-2', { ordinal: 2, text: 'Half', streaming: true }), { dedupe: true }), EACH);
    await rec.value(server.event('message.updated', E.message('item-2-message', { role: 'assistant', text: 'Half and whole' })), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.assistant_message('item-2', { ordinal: 2, text: 'Half and whole' }), { dedupe: true }), EACH);
    await rec.value(server.event('checkpoint.captured', E.checkpoint('checkpoint-1')), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.checkpoint('item-3', { ordinal: 3 }), { dedupe: true }), EACH);
    rec.note('a marked body whose record is missing');
    await rec.value(rawEvent(900, 'turn-item.updated', ITEM.assistant_message('item-4', { ordinal: 4, messageId: 'nowhere', text: '', textOmitted: true })), EACH);
    await rec.value(rawEvent(901, 'turn-item.updated', ITEM.checkpoint('item-5', { ordinal: 5, checkpointId: 'nowhere', files: [], filesOmitted: true })), EACH);
    rec.note('the record arrives after its item: the item is not restored later');
    await rec.value(rawEvent(902, 'message.updated', E.message('nowhere', { text: 'Too late' })), EACH);
  },
  'snapshot-flags': async (rec) => {
    const server = new Server({ ...populated(), messages: [E.message('item-1-message', { text: 'Question 1' }), E.message('item-2-message', { text: 'Answer 2', role: 'assistant' })],
      turnItems: [user(1), answer(2, 1), ITEM.checkpoint('item-cp', { ordinal: 3 }), ITEM.subagent('item-sub', { ordinal: 4 }), queuedItem()],
      visibleTurnItems: [user(1), answer(2, 1), ITEM.checkpoint('item-cp', { ordinal: 3 }), ITEM.subagent('item-sub', { ordinal: 4 })].map((item) => row(item)),
      runs: [...populated().runs, queuedRun()] });
    await opened(rec, server);
    for (const compactItems of [true, false]) for (const compactIds of [true, false]) for (const dedupe of [true, false]) {
      rec.note(`compact items ${compactItems}, compact ids ${compactIds}, deduped bodies ${dedupe}: the state stays the same`);
      await rec.value(server.snapshot({ compactItems, compactIds, dedupe }), EACH);
    }
  },
  'compact-ids': async (rec) => {
    rec.note('ids inside records are indexes; ids deeper inside stay strings; a numeric string id stays a string');
    const server = new Server({ ...populated(), turnItems: [user(1, { messageId: '0' }), ITEM.handoff('item-2', { ordinal: 2 }), ITEM.fork('item-3', { ordinal: 3 }),
      ITEM.user_input_request('item-4', { ordinal: 4 }), ITEM.notification('item-5', { ordinal: 5, source: { kind: 'delegated_task', taskIds: ['sub-1', 'node-1'], childThreadId: 'c' } }),
      ITEM.dynamic_tool('item-6', { ordinal: 6, input: { id: 5, threadId: 7, itemIds: [1, 2], item: { id: 9 } } })] });
    await opened(rec, server);
    await rec.value(server.event('turn-item.updated', ITEM.dynamic_tool('item-6', { ordinal: 6, input: { id: 6, threadId: 8 } })), EACH);
  },
  'queued-runs': async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], turnItems: [user(1)] });
    await opened(rec, server);
    rec.note('a queued turn stays hidden until its run leaves the queue');
    await rec.value(server.event('run.created', queuedRun()), EACH);
    await rec.value(server.event('turn-item.updated', queuedItem()), EACH);
    await rec.value(server.event('turn-item.updated', tool(6, 1)), EACH);
    await rec.value(server.event('run.updated', queuedRun({ status: 'starting', startedAt: E.at(20) })), EACH);
    rec.note('the item can come after the run left the queue');
    await rec.value(server.event('run.created', queuedRun({ id: 'run-r', ordinal: 6 })), EACH);
    await rec.value(server.event('run.updated', queuedRun({ id: 'run-r', ordinal: 6, status: 'running', startedAt: E.at(21) })), EACH);
    await rec.value(server.event('turn-item.updated', queuedItem({ id: 'item-r', runId: 'run-r', ordinal: 7 })), EACH);
    rec.note('cancelled before delivery stays hidden, cancelled after it started is shown');
    await rec.value(server.event('run.created', queuedRun({ id: 'run-c', ordinal: 8 })), EACH);
    await rec.value(server.event('turn-item.updated', queuedItem({ id: 'item-c', runId: 'run-c', ordinal: 8 })), EACH);
    await rec.value(server.event('run.updated', queuedRun({ id: 'run-c', ordinal: 8, status: 'cancelled', completedAt: E.at(22) })), EACH);
    await rec.value(server.event('run.updated', queuedRun({ id: 'run-c', ordinal: 8, status: 'cancelled', startedAt: E.at(22), completedAt: E.at(23) })), EACH);
    await rec.value(server.event('turn-item.updated', queuedItem({ id: 'item-c', runId: 'run-c', ordinal: 8, text: 'Again' })), EACH);
    rec.note('a running run goes back to the queue: its queued input is hidden again; steers are not');
    await rec.value(server.event('turn-item.updated', queuedItem({ id: 'item-steer', runId: 'run-q', ordinal: 9, inputIntent: 'steer' })), EACH);
    await rec.value(server.event('run.updated', queuedRun()), EACH);
    await rec.value(server.event('run.updated', queuedRun({ status: 'running', startedAt: E.at(24) })), EACH);
  },
  rollback: async (rec) => {
    const runs = [1, 2, 3].map((n) => E.run(`run-${n}`, { ordinal: n, status: 'completed' }));
    const server = new Server({ runs, turnItems: [user(1), answer(2, 1), user(3, { runId: 'run-2' }), tool(4, 2), answer(5, 2), user(6, { runId: 'run-3' }), tool(7, null)] });
    await opened(rec, server);
    await rec.value(server.event('checkpoint.rollback-requested', { scopeId: 'scope-1', checkpointId: 'checkpoint-1', requestedAt: E.at(30) }), EACH);
    await rec.value(server.event('run.updated', E.run('run-2', { ordinal: 2, status: 'rolled_back' })), EACH);
    await rec.value(server.event('run.updated', E.run('run-3', { ordinal: 3, status: 'rolled_back' })), EACH);
    await rec.value(server.event('turn-item.updated', answer(5, 2, { text: 'Update of a hidden item' })), EACH);
    await rec.value(server.event('turn-item.updated', tool(8, 3)), EACH);
    await rec.value(server.event('run.created', E.run('run-4', { ordinal: 4 })), EACH);
    await rec.value(server.event('turn-item.updated', user(9, { runId: 'run-4' })), EACH);
  },
  interrupts: async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], attempts: [E.attempt('attempt-1', 'run-1')], turnItems: [user(1), tool(2, 1)] });
    await opened(rec, server);
    const result = ITEM.run_interrupt_result('item-result', { ordinal: 4, nodeId: 'attempt-1-node' });
    await rec.value(server.event('turn-item.updated', result), EACH);
    rec.note('a superseded attempt hides the result unless a request for the run exists');
    await rec.value(server.event('run-attempt.updated', E.attempt('attempt-1', 'run-1', { status: 'superseded' })), EACH);
    await rec.value(server.event('turn-item.updated', result), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.run_interrupt_request('item-request', { ordinal: 3, runId: 'run-other' })), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.run_interrupt_request('item-request-2', { ordinal: 3 })), EACH);
    await rec.value(server.event('turn-item.updated', { ...result, updatedAt: E.at(70) }), EACH);
    rec.note('the request turns into another item: the result is hidden again');
    await rec.value(server.event('turn-item.updated', ITEM.system_notice('item-request-2', { ordinal: 3 })), EACH);
  },
  'keeps-fields': async (rec) => {
    const server = new Server(populated());
    await opened(rec, server);
    rec.note('what a run returned, token usage and goals survive updates that leave them out; null replaces');
    await rec.value(server.event('run.output-submitted', { runId: 'run-2', output: { value: [1, { a: null }], submittedAt: E.at(40) } }), EACH);
    await rec.value(server.event('run.updated', E.run('run-2', { ordinal: 2, status: 'waiting' })), EACH);
    await rec.value(server.event('run.updated', E.run('run-2', { ordinal: 2, status: 'waiting', output: { value: 'new', submittedAt: E.at(41) } })), EACH);
    await rec.value(server.event('provider-turn.updated', E.providerTurn('turn-1', { status: 'completed' })), EACH);
    await rec.value(server.event('provider-thread.updated', E.providerThread('pt-1', { goal: null, contextUsage: null })), EACH);
    rec.note('a queued placeholder does not become the active provider thread, another thread\'s neither');
    await rec.value(server.event('provider-thread.updated', E.providerThread('pt-q', { status: 'not_loaded', firstRunOrdinal: null, nativeThreadRef: null, providerSessionId: null })), EACH);
    await rec.value(server.event('provider-thread.updated', E.providerThread('pt-x', { appThreadId: 'thread-other' })), EACH);
    await rec.value(server.event('provider-thread.updated', E.providerThread('pt-3')), EACH);
    rec.note('visits without opens keep them; some thread events do not count as activity');
    await rec.value(server.event('thread.visit-recorded', { lastVisitedAt: E.at(50), opens: { openedAt: 1, score: 2, picks: [{ query: 'a', at: 1 }] } }), EACH);
    await rec.value(server.event('thread.visit-recorded', { lastVisitedAt: E.at(51) }), EACH);
    await rec.value(server.event('provider-session.detached', { providerSessionId: 'unknown', detachedAt: E.at(52) }), EACH);
    await rec.value(server.event('run.background-work-cancelled', { runId: 'run-missing', restartCancelledBackgroundWork: [] }), EACH);
    rec.note('an item keeps its deferred work when an update leaves it out');
    await rec.value(server.event('turn-item.updated', tool(8, 2, { deferredWork: { cursor: 'work', itemCount: 4, lastOrdinal: 12 } })), EACH);
    await rec.value(server.event('turn-item.updated', tool(8, 2, { title: 'No cursor here' })), EACH);
  },
  ordering: async (rec) => {
    rec.note('local rows are ordered by ordinal, then id; an ordinal can change');
    const server = new Server({ runs: [E.run('run-1')], turnItems: [user(10), tool(20, 1)] });
    await opened(rec, server);
    await rec.value(server.event('turn-item.updated', tool(15, 1)), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.reasoning('item-aa', { ordinal: 15 })), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.reasoning('item-00', { ordinal: 15 })), EACH);
    await rec.value(server.event('turn-item.updated', tool(5, 1)), EACH);
    await rec.value(server.event('turn-item.updated', tool(5, 1, { ordinal: 30 })), EACH);
    await rec.value(server.event('turn-item.updated', tool(20, 1, { ordinal: 1 })), EACH);
    await rec.value(server.event('turn-item.updated', tool(15, 1, { title: 'Same place' })), EACH);
  },
  inherited: async (rec) => {
    const source = { threadId: 'thread-source', runId: 'run-source' };
    const old = [user(1, source), answer(2, 1, source)];
    const server = new Server({ thread: E.thread({ lineage: { parentThreadId: 'thread-source', relationshipToParent: 'fork', rootThreadId: 'thread-source' },
      forkedFrom: { type: 'run', threadId: 'thread-source', runId: 'run-source' } }), runs: [E.run('run-1')], turnItems: [ITEM.fork('item-fork', { ordinal: 1, runId: null }), tool(2, 1, { id: 'item-own' })],
      visibleTurnItems: [...old.map((item) => row(item, { visibility: 'inherited' })), row(ITEM.fork('item-fork', { ordinal: 1, runId: null }), { visibility: 'synthetic' }), row(tool(2, 1, { id: 'item-own' }))] });
    await opened(rec, server);
    await rec.value(server.event('turn-item.updated', user(3, { runId: 'run-1' })), EACH);
    rec.note('an inherited row becomes local when this thread sends the item');
    await rec.value(server.event('turn-item.updated', { ...old[1], threadId: E.THREAD, ordinal: 2 }), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.fork('item-fork', { ordinal: 1, runId: null, title: 'Fork' })), EACH);
    await rec.value(server.event('run.updated', E.run('run-1', { status: 'rolled_back' })), EACH);
  },
  requests: async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], turnItems: [user(1)], runtimeRequests: [] });
    await opened(rec, server);
    for (const [kind, item] of [['command', ITEM.approval_request('item-approval', { ordinal: 2, status: 'waiting' })], ['user_input', ITEM.user_input_request('item-question', { ordinal: 3, status: 'waiting' })]]) {
      await rec.value(server.event('runtime-request.updated', E.request(item.requestId, { kind })), EACH);
      await rec.value(server.event('turn-item.updated', item), EACH);
    }
    for (const status of ['resolved', 'expired', 'cancelled', 'pending']) await rec.value(server.event('runtime-request.updated', E.request('request-approval', { status, responseCapability: { type: 'not_resumable', reason: 'gone' } })), EACH);
    await rec.value(server.event('runtime-request.updated', E.request('request-question', { kind: 'user_input', status: 'resolved', responseCapability: { type: 'message' }, answers: { q1: ['all'], q2: null } })), EACH);
  },
  streaming: async (rec) => {
    const server = new Server({ runs: [E.run('run-1')], turnItems: [user(1)] });
    await opened(rec, server);
    let text = '';
    for (let i = 0; i < 90; i++) {
      text += `word${i} \u{1F30A} `;
      const done = i === 89;
      await rec.value(server.event('message.updated', E.message('item-2-message', { role: 'assistant', text, streaming: !done, updatedAt: E.at(100 + i) })));
      await rec.value(server.event('turn-item.updated', answer(2, 1, { text, messageId: 'item-2-message', streaming: !done, status: done ? 'completed' : 'running' }), { dedupe: true }));
    }
  },
  text: async (rec) => {
    rec.note('escapes, surrogate pairs, right-to-left text, controls, large numbers');
    const server = new Server({ runs: [E.run('run-1')] });
    await opened(rec, server);
    const samples = ['\u0000\u0001\u001e\u001f', '"\\/\b\f\n\r\t', '  ﻿', '\u{1F469}‍\u{1F4BB}\u{10FFFF}', 'שלום ‮abc‬', 'é é', '{"kind":"synchronized"}', '🌊'.repeat(200), '<script>&amp;</script>'];
    for (const [i, text] of samples.entries()) await rec.value(server.event('turn-item.updated', answer(i + 1, 1, { text })), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.dynamic_tool('item-n', { ordinal: 50, input: { big: 9007199254740991, neg: -0.5, exp: 1e21, small: 1e-7, zero: 0, 'key "x"': '\u0007' } })), EACH);
    await rec.value(server.event('turn-item.updated', ITEM.compaction('item-c', { ordinal: 51, beforeTokenCount: 9007199254740991, afterTokenCount: 0 })), EACH);
  },
};

export { EACH, opened, user, answer, tool, populated, queuedItem, queuedRun, contracts, rawUnchecked };
