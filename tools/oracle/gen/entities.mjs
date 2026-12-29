// Synthetic entities in wire form. Everything goes through T3's own codecs before it is used (server.mjs), so a
// field T3 does not know or a value it refuses stops the run.
export const THREAD = 'thread-gen';
export const PROJECT = 'project-gen';
const SELECTION = { instanceId: 'ternFake', model: 'tern-fast', options: [{ id: 'effort', value: 'high' }] };
const OTHER_SELECTION = { instanceId: 'ternOther', model: 'tern-slow' };

/** A minute per step, so every timestamp in a session is different and readable. */
export const at = (minute) => new Date(Date.UTC(2026, 5, 20) + (minute % 500_000) * 60_000).toISOString();

export const thread = (over = {}) => ({
  createdBy: 'user', creationSource: 'mobile', id: THREAD, projectId: PROJECT, title: 'Generated thread', providerInstanceId: 'ternFake',
  modelSelection: SELECTION, runtimeMode: 'approval-required', interactionMode: 'default', branch: 'main', worktreePath: null,
  activeProviderThreadId: null, lineage: { parentThreadId: null, relationshipToParent: null, rootThreadId: THREAD }, forkedFrom: null,
  createdAt: at(0), updatedAt: at(0), archivedAt: null, settledOverride: null, settledAt: null, lastVisitedAt: null, deletedAt: null, ...over,
});

export const run = (id, over = {}) => ({
  id, threadId: THREAD, ordinal: 1, providerInstanceId: 'ternFake', modelSelection: SELECTION, providerThreadId: null,
  userMessageId: `${id}-message`, rootNodeId: null, activeAttemptId: null, status: 'running', requestedAt: at(1), startedAt: at(1),
  completedAt: null, checkpointId: null, contextHandoffId: null, ...over,
});

export const attempt = (id, runId, over = {}) => ({
  id, runId, attemptOrdinal: 1, rootNodeId: `${id}-node`, providerInstanceId: 'ternFake', providerThreadId: 'pt-1', providerTurnId: null,
  reason: 'initial', status: 'running', startedAt: at(1), completedAt: null, ...over,
});

export const node = (id, over = {}) => ({
  id, threadId: THREAD, runId: null, parentNodeId: null, rootNodeId: id, kind: 'root_turn', status: 'running', countsForRun: true,
  providerThreadId: null, providerTurnId: null, nativeItemRef: null, runtimeRequestId: null, checkpointScopeId: null, startedAt: at(1),
  completedAt: null, ...over,
});

export const subagent = (id, over = {}) => ({
  id, threadId: THREAD, runId: 'run-1', parentNodeId: 'node-1', origin: 'app_owned', createdBy: 'agent', driver: 'acpRegistry',
  providerInstanceId: 'ternFake', providerThreadId: null, childThreadId: `${id}-child`, nativeTaskRef: null, prompt: `Prompt of ${id}`,
  title: `Task ${id}`, model: 'tern-fast', status: 'running', result: null, startedAt: at(2), completedAt: null, updatedAt: at(2), ...over,
});

const capabilities = () => ({
  sessions: { supportsProviderSwitchingViaHandoff: true }, threads: { canForkFromTurn: true, canForkThread: true },
  turns: { supportsActiveSteering: true, supportsInterrupt: true, supportsSteeringByInterruptRestart: false, supportsNativeResume: false },
});

/** Capability structs have many required flags: the ones not named are filled by [fill], which knows the schema. */
export const providerSession = (id, fill, over = {}) => ({
  id, driver: 'acpRegistry', providerInstanceId: 'ternFake', status: 'ready', cwd: '/work', model: 'tern-fast', capabilities: fill(capabilities()),
  extensionStatuses: [{ key: 'mcp', text: 'ready' }], createdAt: at(1), updatedAt: at(1), lastError: null, ...over,
});

export const providerThread = (id, over = {}) => ({
  id, driver: 'acpRegistry', providerInstanceId: 'ternFake', providerSessionId: 'ps-1', appThreadId: THREAD, ownerNodeId: null,
  nativeThreadRef: { driver: 'acpRegistry', nativeId: `native-${id}`, strength: 'strong' }, nativeConversationHeadRef: null, status: 'active',
  firstRunOrdinal: 1, lastRunOrdinal: 1, handoffIds: [], forkedFrom: null, createdAt: at(1), updatedAt: at(1),
  pendingBackgroundTasks: [{ taskId: 'task-1', kind: 'command', description: 'Dev server', command: 'npm run dev' }],
  contextUsage: { usedTokens: 1200, maxTokens: 200000 }, nativeMetadata: { modelSelection: SELECTION, title: 'Native title' },
  goal: { objective: 'Ship it', status: 'active', tokensUsed: 10 }, ...over,
});

export const providerTurn = (id, over = {}) => ({
  id, providerThreadId: 'pt-1', nodeId: 'node-1', runAttemptId: 'attempt-1', nativeTurnRef: null, ordinal: 1, status: 'running',
  startedAt: at(1), completedAt: null, ...over,
});

export const request = (id, over = {}) => ({
  id, nodeId: 'node-1', providerTurnId: null, nativeRequestRef: null, kind: 'command', status: 'pending',
  responseCapability: { type: 'live', providerSessionId: 'ps-1', supportsFeedback: false }, createdAt: at(3), resolvedAt: null, ...over,
});

export const message = (id, over = {}) => ({
  createdBy: 'user', creationSource: 'mobile', id, threadId: THREAD, runId: 'run-1', nodeId: null, role: 'user', text: `Text of ${id}`,
  attachments: [], streaming: false, createdAt: at(2), updatedAt: at(2), ...over,
});

export const plan = (id, over = {}) => ({
  id, threadId: THREAD, runId: 'run-1', nodeId: 'node-1', status: 'active', kind: 'proposed_plan', markdown: '# Plan', ...over,
});

export const checkpointScope = (id, over = {}) => ({
  id, threadId: THREAD, runId: null, nodeId: 'node-1', parentScopeId: null, providerThreadId: null, kind: 'root_run', ordinalWithinParent: 0,
  advancesAppRunCount: true, cwd: '/work', createdAt: at(1), ...over,
});

export const FILES = [{ path: 'src/tide.ts', kind: 'modified', additions: 3, deletions: 1 }, { path: 'README.md', kind: 'added', additions: 9, deletions: 0 }];

export const checkpoint = (id, over = {}) => ({
  id, threadId: THREAD, scopeId: 'scope-1', runId: 'run-1', nodeId: 'node-1', parentCheckpointId: null, ordinalWithinScope: 1, appRunOrdinal: 1,
  ref: `refs/t3/${id}`, status: 'ready', files: FILES, capturedAt: at(4), ...over,
});

export const handoff = (id, over = {}) => ({
  id, threadId: THREAD, targetRunId: 'run-1', fromProviderThreadIds: ['pt-1'], toProviderThreadId: 'pt-2', coveredRunOrdinals: { from: 1, to: 1 },
  strategy: 'full_thread_summary', status: 'ready', summaryMessageId: null, summaryText: 'Summary', createdByProviderInstanceId: null,
  createdAt: at(5), updatedAt: at(5), ...over,
});

const TOKENS = { usedTokens: 900, maxTokens: 200000, inputTokens: 800, outputTokens: 100, promptCacheTtlMs: 300000, updatedAt: at(5) };

export const transfer = (id, over = {}) => ({
  id, type: 'fork', sourceThreadId: 'thread-source', targetThreadId: THREAD, targetRunId: null,
  sourcePoint: { threadId: 'thread-source', runId: 'run-source' }, basePoint: null, sourceProviderInstanceId: 'ternFake',
  targetProviderInstanceId: 'ternFake', sourceTokenUsage: TOKENS, resolution: null, status: 'pending', createdBy: 'user',
  error: null, createdAt: at(5), updatedAt: at(5), consumedAt: null, ...over,
});

export const tokenUsage = (over = {}) => ({ ...TOKENS, ...over });

const base = (type, id, over) => ({
  id, threadId: THREAD, runId: 'run-1', nodeId: null, providerThreadId: null, providerTurnId: null, nativeItemRef: null, parentItemId: null,
  ordinal: 1, status: 'completed', title: null, startedAt: at(2), completedAt: at(3), updatedAt: at(3), type, ...over,
});

const IMAGE = { type: 'image', id: 'att-image', name: 'shot.png', mimeType: 'image/png', sizeBytes: 1234 };
const FILE = { type: 'file', id: 'att-file', name: 'log.txt', mimeType: 'text/plain', sizeBytes: 55 };
const FUTURE_ATTACHMENT = { type: 'hologram', id: 'att-holo', name: 'scene.holo', mimeType: 'model/x-holo', sizeBytes: 7 };

/** One of each turn-item type. Optional fields the view has are set. */
export const ITEM = {
  user_message: (id, over) => base('user_message', id, { createdBy: 'user', creationSource: 'mobile', messageId: `${id}-message`,
    inputIntent: 'turn_start', text: `Text of ${id}-message`, attachments: [IMAGE, FILE, FUTURE_ATTACHMENT],
    modelSwitch: { from: SELECTION, to: OTHER_SELECTION }, freshContext: true, ...over }),
  assistant_message: (id, over) => base('assistant_message', id, { messageId: `${id}-message`, phase: 'final_answer', text: `Text of ${id}-message`,
    streaming: false, attachments: [IMAGE], ...over }),
  reasoning: (id, over) => base('reasoning', id, { text: 'Thinking about tides', streaming: false, ...over }),
  proposed_plan: (id, over) => base('proposed_plan', id, { planId: 'plan-1', markdown: '# Plan\n\n- one', streaming: false, ...over }),
  todo_list: (id, over) => base('todo_list', id, { planId: 'plan-2', steps: [{ id: 's1', text: 'First', status: 'completed', durationMs: 5 },
    { id: 's2', text: 'Second', status: 'running' }], explanation: 'Why', ...over }),
  user_input_request: (id, over) => base('user_input_request', id, { requestId: 'request-question', responseMode: 'message', questions: [
    { id: 'q1', header: 'Scope', question: 'Which scope?', options: [{ label: 'All', description: 'Everything', value: 'all', preview: 'p' }],
      multiSelect: true, allowCustomAnswer: false, required: false }], ...over }),
  file_change: (id, over) => base('file_change', id, { fileName: 'src/tide.ts', additions: 3, deletions: 1, diffStr: '@@ -1 +1 @@\n-a\n+b',
    oldStr: 'a', newStr: 'b', changes: [{ operation: 'rename', path: 'b.ts', oldPath: 'a.ts', fileType: 'ts' }], ...over }),
  command_execution: (id, over) => base('command_execution', id, { input: 'ls -la', output: 'total 0', exitCode: 2, outputIndicatesFailure: true,
    monitor: true, toolNonExecutionKind: 'declined', toolSurface: 'computer', ...over }),
  file_search: (id, over) => base('file_search', id, { pattern: 'tide', results: [{ fileName: 'a.ts', line: 3, column: 2, preview: 'tide' }], ...over }),
  web_search: (id, over) => base('web_search', id, { patterns: ['tides'], results: [{ title: 'Tides', url: 'https://example.invalid/t', snippet: 's' }], ...over }),
  approval_request: (id, over) => base('approval_request', id, { requestId: 'request-approval', requestKind: 'command', prompt: 'Run it?',
    reason: 'It writes', fullAccessOverride: 'ask_rule', appName: 'Shell', options: [{ decision: 'accept', label: 'Yes', warning: 'Careful' }],
    pushHooks: { branch: 'main', files: ['.githooks/pre-push'], commands: [{ name: 'lint', command: 'npm run lint' }] }, ...over }),
  checkpoint: (id, over) => base('checkpoint', id, { checkpointId: 'checkpoint-1', scopeId: 'scope-1', files: FILES,
    filesTotal: { count: 40, additions: 100, deletions: 20 }, ...over }),
  run_interrupt_request: (id, over) => base('run_interrupt_request', id, { message: 'Stop', unresponsiveAt: at(9), ...over }),
  run_interrupt_result: (id, over) => base('run_interrupt_result', id, { message: 'Stopped', ...over }),
  system_notice: (id, over) => base('system_notice', id, { message: 'Sign in needed', level: 'info', mcpSignIn: { server: 'tracker' }, ...over }),
  error: (id, over) => base('error', id, { failure: { class: 'usage_limit', message: 'Limit reached', code: '429', retryable: false, resetAt: at(99) },
    retry: { attempt: 1, maxAttempts: 3, retryDelayMs: 500 }, ...over }),
  compaction: (id, over) => base('compaction', id, { driver: 'acpRegistry', summary: 'Shorter', beforeTokenCount: 9000, afterTokenCount: 900, ...over }),
  handoff: (id, over) => base('handoff', id, { contextHandoffId: 'handoff-1', fromProviderThreadIds: ['pt-1'], toProviderThreadId: 'pt-2',
    fromProviderInstanceIds: ['ternFake'], toProviderInstanceId: 'ternOther', fromModelSelections: [SELECTION], toModel: 'tern-slow',
    strategy: 'delta_since_target_last_seen', summary: 'Summary', ...over }),
  fork: (id, over) => base('fork', id, { source: { type: 'run', threadId: 'thread-source', runId: 'run-source' }, targetThreadId: THREAD, ...over }),
  thread_created: (id, over) => base('thread_created', id, { targetThreadId: 'thread-new', targetRunId: 'run-new', targetProviderInstanceId: 'ternFake',
    targetModel: 'tern-fast', ...over }),
  secret_request: (id, over) => base('secret_request', id, { label: 'Token', reason: 'To sign in', url: 'https://example.invalid', placeholder: 'abc',
    fields: [{ name: 'email', label: 'Email', secret: false }, { name: 'pw', label: 'Password' }], secretStatus: 'pending', ...over }),
  link_request: (id, over) => base('link_request', id, { url: 'https://example.invalid', reason: 'Delegate', label: 'VPS', hint: 'vps',
    environmentId: 'environment-2', requestedAccess: 'full-access', linkStatus: 'linked', linkedLabel: 'VPS', linkedAccess: 'full-access', ...over }),
  handoff_request: (id, over) => base('handoff_request', id, { environmentId: 'environment-2', label: 'VPS', projectId: 'project-2', continuationPrompt: 'Go on',
    handoffStatus: 'accepted', acceptedEnvironmentId: 'environment-2', acceptedLabel: 'VPS', ...over }),
  feedback_request: (id, over) => base('feedback_request', id, { feedbackStatus: 'pending', preview: { kind: 'bug', subject: 'S', expected: 'E',
    actual: 'A', workaround: '', trace: { turns: 1, textTurns: 1, truncated: false, entries: [{ turn: 1, type: 'tool', tool: 'ls', outcome: 'ok' }] } },
    conversationTrace: { turns: 1, textTurns: 1, truncated: false, entries: [{ turn: 1, type: 'user', text: 'hi', length: 2 }] }, ...over }),
  subagent: (id, over) => base('subagent', id, { subagentId: 'sub-1', origin: 'app_owned', driver: 'acpRegistry', providerInstanceId: 'ternFake',
    childThreadId: 'sub-1-child', prompt: 'Prompt of sub-1', progress: 'Half way', result: null,
    remoteChild: { environmentId: 'environment-2', threadId: 'thread-remote', label: 'VPS', title: 'Remote' }, ...over }),
  dynamic_tool: (id, over) => base('dynamic_tool', id, { toolName: 'lookup', viewedImagePath: 'a.png', input: { query: 'tide', deep: { list: [1, null, true] } },
    output: { ok: false, rows: [] }, toolIcon: { _tag: 'website', pageUrl: 'https://example.invalid' },
    toolSource: { key: 'mcp:lookup', name: 'Lookup', kind: 'integration' }, ...over }),
  notification: (id, over) => base('notification', id, { source: { kind: 'subagent', childThreadId: 'sub-1-child' }, outcome: 'completed', summary: 'Done',
    detail: 'All checks passed', ...over }),
};

export const shellThread = (id, over = {}) => ({
  createdBy: 'user', creationSource: 'mobile', id, projectId: PROJECT, title: `Thread ${id}`, providerInstanceId: 'ternFake',
  modelSelection: SELECTION, runtimeMode: 'approval-required', interactionMode: 'default', branch: 'main', worktreePath: null,
  lineage: { parentThreadId: null, relationshipToParent: null, rootThreadId: id }, forkedFrom: null, activeProviderThreadId: null,
  latestRunId: null, activeRunId: null, status: 'idle', pendingRuntimeRequest: null, latestVisibleMessage: null, latestUserMessageAt: null,
  hasActionableProposedPlan: false, itemCount: 0, visibleItemCount: 0, createdAt: at(0), updatedAt: at(0), archivedAt: null,
  settledOverride: null, settledAt: null, deletedAt: null, ...over,
});

export const identity = (name) => ({ canonicalKey: `example.invalid/${name}`, locator: { source: 'git-remote', remoteName: 'origin',
  remoteUrl: `https://example.invalid/${name}.git` } });

export const project = (id, over = {}) => ({
  id, title: `Project ${id}`, workspaceRoot: `/work/${id}`, repositoryIdentity: null, defaultModelSelection: null, scripts: [],
  createdAt: at(0), updatedAt: at(0), ...over,
});

export { SELECTION, OTHER_SELECTION, base };
