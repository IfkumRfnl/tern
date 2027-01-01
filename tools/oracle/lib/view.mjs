// The canonical view: the fields the official mobile UI reads, see core/testing/VIEW.md for the citations.
// A spec is a list of entries: a name takes the value as it is on the wire, [name, spec] takes part of it.
import { createHash } from 'node:crypto';

const MODEL = 'modelSelection';
const LINEAGE = ['lineage', ['parentThreadId', 'relationshipToParent', 'rootThreadId', 'sideChat', 'workflowStep']];
const THREAD_COMMON = [
  'id', 'projectId', 'title', 'providerInstanceId', MODEL, 'runtimeMode', 'interactionMode', 'branch', 'worktreePath',
  'linkedPullRequest', 'pullRequests', 'branchPullRequest', 'issues', 'activeProviderThreadId', 'linkOrigin', 'delegatedFrom',
  'workflowRun', LINEAGE, 'forkedFrom', 'creationSource', 'createdAt', 'updatedAt', 'archivedAt', 'settledOverride', 'settledAt',
  'unsettledAt', 'snoozedUntil', 'snoozedAt', 'limitRecovery', 'pinnedAt', 'autoSettleDisabledAt', 'pinOrderKey', 'activeOrderKey',
  'tags', 'lastVisitedAt', 'opens', 'titleRegeneration', 'deletedAt',
];
const ITEM_BASE = [
  'id', 'type', 'threadId', 'runId', 'nodeId', 'providerThreadId', 'providerTurnId', ['nativeItemRef', ['nativeId']], 'parentItemId',
  'ordinal', 'status', 'title', 'startedAt', 'completedAt', 'updatedAt', 'deferredWork', 'toolNonExecutionKind', 'toolSurface',
  'toolIcon', 'toolSource',
];
const REMOTE_CHILD = ['remoteChild', ['environmentId', 'threadId', 'label', 'title']];

export const ITEMS = {
  user_message: ['createdBy', 'creationSource', 'messageId', 'scheduledTaskId', 'senderThreadId', 'linkedSender', 'idleCompaction',
    'workflowScript', 'freshContext', 'inputIntent', 'text', 'context', 'attachments', 'modelSwitch'],
  assistant_message: ['phase', 'delivery', 'messageId', 'text', 'attachments', 'streaming'],
  reasoning: ['text', 'streaming'],
  proposed_plan: ['planId', 'markdown', 'streaming'],
  todo_list: ['steps'],
  user_input_request: ['requestId', 'questions', 'questionAnswer', 'responseMode'],
  file_change: ['fileName', 'additions', 'deletions', 'diffStr', 'oldStr', 'newStr', 'changes'],
  command_execution: ['input', 'output', 'outputOmitted', 'outputIndicatesFailure', 'exitCode', 'monitor'],
  file_search: ['pattern', 'results'],
  web_search: ['patterns', 'results'],
  approval_request: ['requestId', 'requestKind', 'prompt', 'reason', 'fullAccessOverride', 'appName', 'pushHooks', 'options'],
  checkpoint: ['checkpointId', 'scopeId', 'files', 'filesTotal'],
  run_interrupt_request: ['message', 'unresponsiveAt'],
  run_interrupt_result: ['message'],
  system_notice: ['message', 'level', 'mcpSignIn'],
  error: ['failure', 'retry'],
  compaction: ['driver', 'summary', 'beforeTokenCount', 'afterTokenCount'],
  handoff: ['contextHandoffId', 'fromProviderInstanceIds', 'toProviderInstanceId', 'fromModelSelections', 'toModel', 'strategy', 'summary'],
  fork: ['source', 'targetThreadId'],
  thread_created: ['targetThreadId'],
  secret_request: ['label', 'reason', 'url', 'placeholder', 'fields', 'secretStatus'],
  link_request: ['url', 'reason', 'environmentId', 'label', 'hint', 'requestedAccess', 'linkStatus', 'linkedLabel', 'linkedAccess', 'failure'],
  handoff_request: ['handoffStatus', 'environmentId', 'label', 'projectId', 'acceptedLabel'],
  feedback_request: ['preview', 'conversationTrace', 'feedbackStatus'],
  subagent: ['subagentId', 'origin', 'driver', 'providerInstanceId', 'childThreadId', REMOTE_CHILD, 'prompt', 'progress', 'result'],
  dynamic_tool: ['toolName', 'viewedImagePath', 'input', 'output', 'outputOmitted'],
  notification: ['source', 'outcome', 'summary', 'detail'],
};

export const SPEC = {
  thread: [...THREAD_COMMON, 'historyOrigin', 'guestShare'],
  runs: ['id', 'ordinal', 'providerInstanceId', MODEL, 'providerThreadId', 'userMessageId', 'rootNodeId', 'activeAttemptId', 'status',
    'queuePosition', 'queueHeld', 'requestedAt', 'startedAt', 'completedAt', 'checkpointId', 'contextHandoffId',
    'manualContinuationOfRunId', 'workStartedAt', 'sourcePlanRef', 'workspacePreparation', 'freshContext'],
  attempts: ['id', 'runId', 'rootNodeId', 'providerTurnId', 'status', 'startedAt', 'completedAt'],
  nodes: ['id', 'runId', 'parentNodeId', 'rootNodeId', 'kind', 'status', 'startedAt', 'completedAt'],
  subagents: ['id', 'runId', 'parentNodeId', 'origin', 'driver', 'providerInstanceId', 'childThreadId', REMOTE_CHILD,
    ['nativeTaskRef', ['nativeId']], 'prompt', 'title', 'model', MODEL, 'status', 'progress', 'workflow', 'result', 'startedAt',
    'completedAt', 'updatedAt'],
  providerSessions: ['id', 'driver', 'providerInstanceId', 'status', 'model', ['capabilities', [
    ['sessions', ['supportsProviderSwitchingViaHandoff']], ['threads', ['canForkThread', 'canForkFromTurn']],
    ['turns', ['supportsActiveSteering', 'supportsInterrupt', 'supportsSteeringByInterruptRestart', 'activeSteeringDuringCompaction', 'supportsNativeResume']],
    ['identity', ['nativeThreadIds']], ['context', ['supportsFullThreadHandoff']]]],
    'extensionStatuses', 'startupPhase', 'startupPhaseThreadId', 'lastError'],
  providerThreads: ['id', 'driver', 'providerInstanceId', 'providerSessionId', 'appThreadId', 'status', 'pendingBackgroundTasks', 'contextUsage',
    ['nativeMetadata', [MODEL]], 'goal'],
  providerTurns: ['id', 'providerThreadId', 'runAttemptId', 'ordinal', 'status', 'tokenUsage'],
  runtimeRequests: ['id', 'nodeId', 'providerTurnId', 'kind', 'status', 'responseCapability', 'createdAt', 'decision', 'feedback', 'answers'],
  messages: ['id', 'runId', 'role', 'text', 'context', 'attachments', 'streaming', 'createdAt', 'updatedAt', 'createdBy', 'creationSource',
    'notification', 'delegatedCompletion', 'senderThreadId', 'linkedSender', 'scheduledTaskId', 'idleCompaction', 'workflowScript',
    'followsThreadSelection'],
  checkpoints: ['id', 'scopeId', 'runId', 'nodeId', 'ordinalWithinScope', 'appRunOrdinal', 'ref', 'status', 'files', 'filesTotal', 'capturedAt'],
  checkpointScopes: ['id', 'runId', 'kind', 'cwd', 'label', 'repositoryPath', 'parentScopeId'],
  contextTransfers: ['id', 'type', 'status', 'sourceThreadId', 'targetThreadId', 'sourcePoint', 'sourceProviderInstanceId', 'sourceTokenUsage', 'resolution'],
  item: ITEM_BASE,
  items: ITEMS,
  row: ['visibility', 'sourceThreadId', 'sourceItemId'],
  shellThread: [...THREAD_COMMON, 'latestRunId', 'latestRunRequestedAt', 'latestRunStartedAt', 'latestRunCompletedAt',
    'latestRunStopRequested', 'latestRunBackgroundWake', 'activeRunId', 'activityRunStartedAt', 'activityRunStatus', 'blockedOnThreadWait',
    'status', 'lastError', 'lastErrorClass', 'lastErrorCode', 'usageLimitResetAt', 'pendingRuntimeRequest', 'pendingGuestMessageCount',
    'latestUserMessageAt', 'latestUserAuthoredMessageAt', 'hasActionableProposedPlan', 'pendingBackgroundTasks',
    'providerInstanceHistory', 'goal', 'itemCount', 'visibleItemCount'],
  shellProject: ['id', 'title', 'hasCustomTitle', 'workspaceRoot', 'repositoryIdentity', 'defaultModelSelection', 'defaultThreadEnvMode',
    'faviconPath', 'projectIcon', 'scripts', 'trackedFolders', 'pinnedAt', 'archivedAt', 'createdAt', 'updatedAt'],
};

/** Booleans whose absence does not mean false. For every other one, false and absent are the same. */
export const THREE_STATE = ['allowCustomAnswer', 'blocking', 'required', 'retryable', 'secret', 'stoppedThere', 'supportsNativeResume'];
const threeState = new Set(THREE_STATE);

function isEmpty(value, key) {
  if (value === null || value === undefined || value === '') return true;
  if (value === false) return !threeState.has(key);
  if (Array.isArray(value)) return value.length === 0;
  return typeof value === 'object' && Object.keys(value).length === 0;
}

/** Keys sorted, empty values left out at every level. Array elements are never left out. */
export function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value === null || typeof value !== 'object') return value;
  const out = {};
  for (const key of Object.keys(value).sort()) {
    const inner = canonical(value[key]);
    if (!isEmpty(inner, key)) out[key] = inner;
  }
  return out;
}

function pick(value, spec) {
  if (value === null || value === undefined) return undefined;
  const out = {};
  for (const entry of spec) {
    if (typeof entry === 'string') out[entry] = value[entry];
    else out[entry[0]] = pick(value[entry[0]], entry[1]);
  }
  return out;
}

const COLLECTIONS = ['runs', 'attempts', 'nodes', 'subagents', 'providerSessions', 'providerThreads', 'providerTurns', 'runtimeRequests',
  'messages', 'checkpoints', 'checkpointScopes', 'contextTransfers'];

// `fullSizeBytes` is the true size where `sizeBytes` had to stay under what older clients accept: readers take the first.
const sized = (view) => (view.attachments?.some?.((a) => a?.fullSizeBytes !== undefined)
  ? { ...view, attachments: view.attachments.map(({ fullSizeBytes, ...a }) => ({ ...a, sizeBytes: fullSizeBytes ?? a.sizeBytes })) } : view);

const itemView = (item) => sized(pick(item, [...SPEC.item, ...ITEMS[item.type]]));

/** [projection] and [history] in wire form; [sync] is T3's own thread status. */
export function threadView(sync, projection, history) {
  const view = { sync, history: pick(history, ['historyCursor', 'hasMoreHistory']) };
  if (projection === null) return canonical(view);
  view.thread = pick(projection.thread, SPEC.thread);
  view.updatedAt = projection.updatedAt;
  for (const name of COLLECTIONS) view[name] = projection[name].map((entity) => sized(pick(entity, SPEC[name])));
  view.items = projection.turnItems.map(itemView);
  view.rows = projection.visibleTurnItems.map((row) => ({ ...pick(row, SPEC.row), item: itemView(row.item) }));
  return canonical(view);
}

const byId = (left, right) => (left.id < right.id ? -1 : left.id > right.id ? 1 : 0);

/** Sorted by id: the inbox and the project list have their own order, the order of the records is not read. */
export function shellView(sync, snapshot) {
  if (snapshot === null) return canonical({ sync });
  return canonical({ sync, olderSettled: snapshot.olderSettled,
    threads: snapshot.threads.map((t) => pick(t, SPEC.shellThread)).sort(byId),
    projects: snapshot.projects.map((p) => pick(p, SPEC.shellProject)).sort(byId) });
}

const LONG = 160;

/** Long strings become a prefix, their UTF-16 length and a digest, so goldens stay small and a difference stays readable. */
export function abbreviate(value) {
  if (typeof value === 'string') {
    if (value.length <= LONG) return value;
    let cut = 48;
    if (/[\ud800-\udbff]/.test(value[cut - 1])) cut -= 1;
    return `${value.slice(0, cut)}…${value.length}#${createHash('sha256').update(value, 'utf8').digest('hex').slice(0, 16)}`;
  }
  if (Array.isArray(value)) return value.map(abbreviate);
  if (value === null || typeof value !== 'object') return value;
  return Object.fromEntries(Object.entries(value).map(([key, inner]) => [key, abbreviate(inner)]));
}

/**
 * The difference to the previous check of the same file: unchanged keys are left out, `-` lists removed keys, and in
 * an array of records "a-b" stands for that range of the previous check's array under the same key.
 */
export function delta(previous, next) {
  const out = {};
  const removed = Object.keys(previous).filter((key) => !(key in next));
  if (removed.length > 0) out['-'] = removed;
  for (const key of Object.keys(next)) {
    if (JSON.stringify(previous[key]) === JSON.stringify(next[key])) continue;
    out[key] = Array.isArray(next[key]) ? arrayDelta(previous[key] ?? [], next[key]) : next[key];
  }
  return out;
}

function arrayDelta(previous, next) {
  const index = new Map(previous.map((value, at) => [JSON.stringify(value), at]));
  const out = [];
  let from = -1, to = -1;
  const flush = () => { if (from >= 0) out.push(`${from}-${to}`); from = -1; };
  for (const value of next) {
    const at = index.get(JSON.stringify(value));
    if (at === undefined) { flush(); out.push(value); continue; }
    if (from >= 0 && at === to + 1) { to = at; continue; }
    flush();
    from = to = at;
  }
  flush();
  return out;
}
