// The demo scenes: threads on the demo server that show at once what the wave of 2026-12-05 built (tasks/WAVE-2026-12-05.md,
// P5). Their activity is the fake agent's, through the server's own commands: delegated tasks for agents, ACP elicitation
// for questions, attachments for pictures. What the fake agent cannot make (agents of Codex and Claude, a goal) goes into
// the manifest that scene-proxy.mjs reads. Shapes follow T3's replay fixtures at 2fe9f932 (subagent, acp_titled_multiselect,
// message_steering, plan_questions). Synthetic data only.
// Usage: node scenes.mjs <base> <projectsDir> <manifest.json> [scene...]   with the pairing token in TERN_PAIRING.
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { createThread, ensureProjects, Follower, id, model, send } from './follow.mjs';
import { picture } from './png.mjs';
import { SandboxClient } from './rpc.mjs';

const [base, projectsDir, manifestFile, ...wanted] = process.argv.slice(2);
const credential = process.env.TERN_PAIRING;
delete process.env.TERN_PAIRING;

/** A repository of a made-up owner: links to it are the project's own, nothing is fetched from it. */
const REMOTE = 'https://github.com/tern-sandbox/harbour.git';
// The models of T3's own subagent fixtures (codex_transcript.ndjson, claude_transcript.ndjson of fixtures/subagent).
const CODEX = { driver: 'codex', model: 'gpt-5.6-luna' };
const CLAUDE = { driver: 'claudeAgent', model: 'claude-sonnet-4-6' };

const manifest = existsSync(manifestFile) ? JSON.parse(readFileSync(manifestFile, 'utf8')) : {};
manifest.subagents ??= {};
manifest.goals ??= {};
manifest.senders ??= {};
manifest.threads ??= {};
const save = () => writeFileSync(manifestFile, JSON.stringify(manifest, null, 2) + '\n');

const running = (f) => f.until(() => f.latestRun()?.status === 'running', 'run running');

/** An app-owned task of the thread's running run, as T3's delegate_task makes one; its subagent record once it shows. */
async function delegate(client, f, threadId, title, task) {
  const run = f.latestRun();
  await client.request('orchestration.dispatchCommand', { type: 'delegated_task.request', createdBy: 'agent', creationSource: 'mobile', commandId: id('cmd'),
    parentThreadId: threadId, parentRunId: run.id, parentNodeId: run.rootNodeId, task, title, modelSelection: model,
    runtimeMode: 'approval-required', interactionMode: 'default' });
  await f.until(() => [...f.subagents.values()].some((s) => s.prompt === task), `subagent ${title}`);
  return [...f.subagents.values()].find((s) => s.prompt === task);
}

/** One prompt after another, each to its end; a question on the way is answered. */
async function turns(client, threadId, prompts, spec = {}) {
  const f = new Follower(client, threadId, spec);
  for (const [i, text] of prompts.entries()) {
    await send(client, threadId, text);
    await f.until(() => f.runs.size > i, 'run started');
    await f.until(() => f.idle(), 'run ended', 600000);
  }
  return f;
}

const SCENES = {
  // A running agent of Codex and a finished one of Claude, under a thread that sent them out.
  async agents(client, projects) {
    const threadId = await createThread(client, projects.harbour, 'Survey with helpers');
    const f = new Follower(client, threadId);
    await send(client, threadId, 'Survey the harbour with two helpers. [tern:wait ms=30000]');
    await running(f);
    const busy = await delegate(client, f, threadId, 'Chart the north pier', 'Chart the north pier moorings, slowly. [tern:wait ms=10800000]');
    const done = await delegate(client, f, threadId, 'Read the buoy log', 'Read the buoy log and sum it up. [tern:tour]');
    manifest.subagents[busy.id] = { ...CODEX, childThreadId: busy.childThreadId };
    manifest.subagents[done.id] = { ...CLAUDE, childThreadId: done.childThreadId };
    save();
    await f.until(() => f.subagents.get(done.id)?.status === 'completed', 'helper done', 240000);
    f.close();
    return threadId;
  },
  // A thread whose helper waits on a question: "Open question from ...".
  async 'needs-input'(client, projects) {
    const threadId = await createThread(client, projects.reef, 'Plan the route');
    const f = new Follower(client, threadId);
    await send(client, threadId, 'Plan the route; a helper will ask which way. [tern:wait ms=20000]');
    await running(f);
    const asker = await delegate(client, f, threadId, 'Ask which way to sail', 'Ask which way the boat should go. [tern:question]');
    const child = new Follower(client, asker.childThreadId, { keep: true });
    await child.until(() => child.pendingSeen, 'question pending');
    child.close();
    f.close();
    return threadId;
  },
  // A paused goal with tokens, time and checks: Resume and Clear (presentProviderGoal).
  async goal(client, projects) {
    const threadId = await createThread(client, projects.reef, 'Tidy the pier docs');
    (await turns(client, threadId, ['Start on the pier docs. [tern:tour seed=4]', 'Keep going. [tern:echo]'])).close();
    manifest.goals[threadId] = { objective: 'Tidy the pier docs until every page has a date and an owner', status: 'paused',
      tokensUsed: 182400, tokenBudget: 500000, timeUsedSeconds: 1260, checks: 3, lastCheck: '4 of 9 pages still lack an owner.' };
    save();
    return threadId;
  },
  // Four pictures in one message, for the gallery.
  async pictures(client, projects) {
    const threadId = await createThread(client, projects.reef, 'Photos of the pier');
    const attachments = [];
    for (const [i, hue] of [205, 30, 140, 280].entries()) {
      const png = picture(480, 320, hue, i + 1);
      const name = `pier-${i + 1}.png`;
      const slot = await client.request('attachments.createUploadUrl', { type: 'image', name, mimeType: 'image/png', sizeBytes: png.length });
      const res = await fetch(new URL(slot.relativeUrl, base), { method: 'POST', headers: { 'content-type': 'image/png' }, body: png });
      if (!res.ok) throw new Error(`upload ${name}: ${res.status} ${await res.text()}`);
      attachments.push({ type: 'image', id: slot.attachmentId, name, mimeType: 'image/png', sizeBytes: png.length });
    }
    const f = new Follower(client, threadId);
    await send(client, threadId, 'Four photos of the pier. Which one shows the crack? [tern:echo]', { attachments });
    await f.until(() => f.idle(), 'run ended');
    f.close();
    return threadId;
  },
  // What another agent wrote into a thread: a long message and a short one, from a thread with a title.
  async relay(client, projects) {
    const from = await createThread(client, projects.harbour, 'Harbour coordinator');
    (await turns(client, from, ['Keep the watches in step. [tern:echo]'])).close();
    const threadId = await createThread(client, projects.reef, 'Tide watch');
    const f = new Follower(client, threadId);
    const sent = [
      ['Check the tide table every three minutes. [tern:tour seed=2]'],
      ['The user asks to switch this watch to the **new** tide table instead of the old one.\n\nStop the old check first, then:\n\n1. Read the new table\n2. Check only that one\n3. Tell me when the tide turns [tern:tour seed=5]', from],
      ['Go on. [tern:echo]', from],
    ];
    for (const [i, [text, sender]] of sent.entries()) {
      const messageId = id('msg');
      if (sender) manifest.senders[messageId] = sender;
      save();
      await send(client, threadId, text, { messageId });
      await f.until(() => f.runs.size > i, 'run started');
      await f.until(() => f.idle(), 'run ended', 240000);
    }
    f.close();
    return threadId;
  },
  // Links to pull requests of the project's repository, and one of somebody else's.
  async pulls(client, projects) {
    const threadId = await createThread(client, projects.harbour, 'Pull request links');
    (await turns(client, threadId, ['Where are the pull requests? [tern:pulls]'])).close();
    return threadId;
  },
  // A multi-select question that wants at least two boxes, left open.
  async choose(client, projects) {
    const threadId = await createThread(client, projects.reef, 'Pick survey areas');
    const f = new Follower(client, threadId, { keep: true });
    await send(client, threadId, 'Which areas shall I survey? [tern:choose min=2]');
    await f.until(() => f.pendingSeen, 'question pending');
    f.close();
    return threadId;
  },
  // A captain (T3's Labs setting, on in demo.ps1) that runs four threads: one works, one wants an approval, one asks, one is done.
  async captain(client, projects) {
    const threadId = await createThread(client, projects.harbour, 'Harbour captain', { captain: true });
    const f = new Follower(client, threadId);
    await send(client, threadId, 'Get the spring release of the harbour app ready.');
    await f.until(() => f.subagents.size >= 4 && f.idle(), 'threads handed out', 45000);
    await f.until(() => [...f.subagents.values()].some((s) => s.status === 'completed'), 'one thread done', 45000);
    f.close();
    return threadId;
  },
  // A run that a usage limit ended. The fake agent cannot hit one, so its failure is made one in the demo server's own data;
  // the machine takes it from there as with a real one (UsageLimitRecoveryWorker.ts): it resets TERN_LIMIT_S seconds later
  // (240), and goes on by itself when asked to. TERN_LIMIT_S=0: the provider gave no reset.
  async limit(client, projects) {
    const threadId = await createThread(client, projects.reef, 'Count the buoys');
    const f = new Follower(client, threadId);
    await send(client, threadId, 'Count every buoy in the bay. [tern:fail]');
    await f.until(() => f.latestRun()?.status === 'failed', 'run failed');
    f.close();
    const seconds = Number(process.env.TERN_LIMIT_S ?? 240);
    const resetAt = seconds > 0 ? new Date(Date.now() + seconds * 1000).toISOString() : null;
    const db = new DatabaseSync(join(dirname(manifestFile), 't3homedemo', 'userdata', 'statev2.sqlite'), { timeout: 5000 });
    const made = db.prepare(`UPDATE orchestration_v2_projection_turn_items SET payload_json = json_set(payload_json, '$.failure.class', 'usage_limit',
      '$.failure.message', 'You''ve hit your 5-hour limit', '$.failure.resetAt', ?) WHERE thread_id = ? AND type = 'error'`).run(resetAt, threadId);
    db.close();
    if (made.changes !== 1) throw new Error(`${made.changes} failures to change`);
    // An event of the thread: the row is told anew and the machine looks at its limits again.
    await client.request('orchestration.dispatchCommand', { type: 'thread.metadata.update', createdBy: 'user', creationSource: 'mobile', commandId: id('cmd'), threadId, title: 'Count all the buoys' });
    return threadId;
  },
  // Many turns: a long one early, answered questions, steers, a sign-off, then enough after them for several pages.
  async history(client, projects) {
    const threadId = await createThread(client, projects.harbour, 'Long voyage log');
    const f = new Follower(client, threadId);
    const one = async (text) => {
      const before = f.runs.size;
      await send(client, threadId, text);
      await f.until(() => f.runs.size > before, 'run started');
      await f.until(() => f.idle(), 'run ended', 600000);
    };
    const steered = async (text, steer) => {
      const before = f.runs.size;
      await send(client, threadId, text);
      await f.until(() => f.runs.size > before && f.latestRun().status === 'running', 'run running');
      await new Promise((ok) => setTimeout(ok, 2500));
      await send(client, threadId, steer, { dispatchMode: { type: 'steer_active', targetRunId: f.latestRun().id } });
      await f.until(() => f.idle(), 'steered run ended', 600000);
    };
    await one('Start the voyage log. [tern:echo]');
    await one('Log every buoy we pass. [tern:many count=400 seed=2]');
    await one('Which way now? Ask me. [tern:question]');
    await steered('Watch the tide for a while. [tern:hold ms=9000]', 'Also note the wind direction. [tern:echo]');
    await one('Sum up the morning. [tern:signoff]');
    await one('Log the afternoon. [tern:many count=60 seed=3]');
    await one('Ask me again before the reef. [tern:question]');
    await steered('Keep an eye on the reef. [tern:hold ms=9000]', 'Slow down near the markers. [tern:echo]');
    for (let i = 0; i < 12; i++) await one(`Log leg ${i + 1}. [tern:many count=30 seed=${10 + i}]`);
    await one('Wrap up the log. [tern:signoff seed=8]');
    f.close();
    return threadId;
  },
};

const client = new SandboxClient(base);
await client.pair(credential);
await client.connect();
const projects = await ensureProjects(client, base, projectsDir, { harbour: REMOTE, reef: null });
let failed = 0;
for (const [name, scene] of Object.entries(SCENES)) {
  if (wanted.length > 0 && !wanted.includes(name)) continue;
  try {
    const started = Date.now();
    manifest.threads[name] = await scene(client, projects);
    save();
    console.log(`${name} ${manifest.threads[name]} ${Math.round((Date.now() - started) / 1000)} s`);
  } catch (e) {
    failed++;
    console.log(`${name} FAILED ${e.message}`);
  }
}
// T3's Thread groups (the proxy adds them): three threads of two projects in one group.
const PIER = { id: 'pier-work', name: 'Pier work' };
manifest.groups = Object.fromEntries(['goal', 'pictures', 'pulls'].map((name) => manifest.threads[name]).filter(Boolean).map((id) => [id, PIER]));
save();
client.close();
process.exit(failed === 0 ? 0 : 1);
