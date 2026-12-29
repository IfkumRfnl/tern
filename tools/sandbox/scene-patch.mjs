// What scene-proxy.mjs changes in what the demo server says: the two things its fake agent cannot make.
//  - Agents of Codex and Claude. The server's own delegated tasks run on the fake agent, so their record says
//    driver "acpRegistry"; for the subagents scenes.mjs names, `driver` and the model become Codex's or Claude's.
//  - A provider goal (only Codex and Claude have goals): set on the thread's provider threads and its summary row.
//  - Thread groups (T3's beta of #51000, newer than the demo server): `group` on the summary rows the scenes name, and
//    the beta on: the `threadGroups` capability and the `threadGroupsEnabled` setting in the server's configuration.
//    Shapes: ThreadGroup in orchestrationV2.ts, environment.ts and settings.ts at f4d575a3e.
//  - Messages from another agent's thread: the server lets only an agent's own tools say so, and puts down what the scenes
//    send as the user's. For the message ids they name, `createdBy` and `senderThreadId` say the agent's thread.
// Shapes: OrchestrationV2Subagent, OrchestrationV2ProviderGoal, OrchestrationV2ProviderThread and the thread summary
// in packages/contracts/src/orchestrationV2.ts of T3 Code at 2fe9f932 (MIT, see NOTICE). Ids may come compact
// (orchestrationV2IdTable.ts): a number under an id key indexes the `ids` table of the record's response.

const isObject = (v) => typeof v === 'object' && v !== null && !Array.isArray(v);

/**
 * `scenes`: { subagents: { [nodeId]: { driver, model } }, goals: { [threadId]: goal | null }, groups: { [threadId]: { id, name } },
 * senders: { [messageId]: threadId } }.
 * Returns `patch(value)`, which changes `value` in place and says whether it changed anything.
 */
export function makePatcher(scenes) {
  const subagents = scenes.subagents ?? {};
  const goals = scenes.goals ?? {};
  const groups = scenes.groups ?? {};
  const senders = scenes.senders ?? {};
  const grouping = Object.keys(groups).length > 0;
  const byChild = new Map(Object.values(subagents).filter((s) => s.childThreadId).map((s) => [s.childThreadId, s]));
  let changed = false;

  const set = (obj, key, value) => {
    if (JSON.stringify(obj[key]) === JSON.stringify(value)) return;
    obj[key] = value;
    changed = true;
  };

  function patchAgent(obj, resolve) {
    if (!('driver' in obj)) return;
    const agent = subagents[resolve(obj.id)] ?? subagents[resolve(obj.subagentId)] ?? byChild.get(resolve(obj.childThreadId));
    if (!agent) return;
    set(obj, 'driver', agent.driver);
    if ('model' in obj) set(obj, 'model', agent.model);
    if ('executedModel' in obj) set(obj, 'executedModel', agent.model);
    if (isObject(obj.modelSelection)) set(obj, 'modelSelection', { ...obj.modelSelection, model: agent.model });
  }

  function patchGoal(obj, resolve) {
    // A provider thread names its app thread; a summary row is the thread itself, with counts.
    const providerThread = 'appThreadId' in obj && 'nativeThreadRef' in obj;
    const summary = 'itemCount' in obj && 'latestUserMessageAt' in obj;
    if (!providerThread && !summary) return;
    const threadId = resolve(providerThread ? obj.appThreadId : obj.id);
    if (!Object.hasOwn(goals, threadId)) return;
    set(obj, 'goal', goals[threadId]);
  }

  /** The message and its item in the timeline. */
  function patchSender(obj, resolve) {
    if (!('createdBy' in obj)) return;
    const from = senders[resolve(obj.messageId)] ?? senders[resolve(obj.id)];
    if (!from) return;
    set(obj, 'createdBy', 'agent');
    set(obj, 'senderThreadId', from);
  }

  function patchGroup(obj, resolve) {
    if (!grouping) return;
    // The configuration: its environment's capabilities, and the settings (whole, or as a settingsUpdated payload).
    if (isObject(obj.capabilities) && 'environmentId' in obj) set(obj, 'capabilities', { ...obj.capabilities, threadGroups: true });
    if (isObject(obj.settings) && 'fastWorktreeCheckout' in obj.settings) set(obj, 'settings', { ...obj.settings, threadGroupsEnabled: true });
    if (!('itemCount' in obj && 'latestUserMessageAt' in obj)) return;
    const threadId = resolve(obj.id);
    if (Object.hasOwn(groups, threadId)) set(obj, 'group', groups[threadId]);
  }

  function walk(value, ids) {
    if (Array.isArray(value)) {
      for (const v of value) walk(v, ids);
      return;
    }
    if (!isObject(value)) return;
    const table = Array.isArray(value.ids) ? value.ids : ids;
    const resolve = (v) => (typeof v === 'number' && table ? table[v] : v);
    patchAgent(value, resolve);
    patchGoal(value, resolve);
    patchGroup(value, resolve);
    patchSender(value, resolve);
    for (const key in value) if (key !== 'ids') walk(value[key], table);
  }

  return (value) => {
    changed = false;
    walk(value, undefined);
    return changed;
  };
}

/** The goal after a `/goal` message (T3's parseGoalCommand): clear, pause, resume, or a new objective. */
export function goalAfter(goal, text) {
  const match = /^\/goal(?:\s+([\s\S]*))?$/u.exec(String(text ?? '').trim());
  if (!match) return undefined;
  const arg = (match[1] ?? '').trim();
  switch (arg.toLowerCase()) {
    case '':
    case 'edit':
      return undefined;
    case 'clear':
      return null;
    case 'pause':
      return goal ? { ...goal, status: 'paused' } : undefined;
    case 'resume':
      return goal ? { ...goal, status: 'active' } : undefined;
    default:
      return { objective: arg, status: 'active', tokensUsed: 0, timeUsedSeconds: 0, checks: 0 };
  }
}
