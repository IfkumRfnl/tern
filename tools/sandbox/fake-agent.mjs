// A self-contained fake coding agent speaking the Agent Client Protocol (ndjson JSON-RPC on stdio).
// The isolated T3 server runs it as an acpRegistry provider with source "local". No network, no login,
// no model: what it does is chosen by "[tern:<scenario> key=value ...]" in the prompt.
import { execFileSync } from 'node:child_process';
import { mkdir, writeFile } from 'node:fs/promises';
import { dirname, join, resolve, sep } from 'node:path';
import { createInterface } from 'node:readline';
import { mcpCaller } from './mcp-call.mjs';
import { codeBlock, markdown, outputLines, paragraph, rng, sentence } from './synth-text.mjs';

const out = (m) => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...m }) + '\n');
const IDLE_EXIT_MS = 15000;
const sessions = new Map();
const pending = new Map();
let nextRequest = 1;
let sessionCounter = 0;
let running = 0;
let idleTimer;

// The server keeps one agent process per thread. Leaving after a quiet spell frees about 43 MB each;
// the server starts a new one and calls session/load when the thread is used again.
function armIdleExit() {
  clearTimeout(idleTimer);
  idleTimer = setTimeout(() => running === 0 && process.exit(0), IDLE_EXIT_MS);
}

function callClient(method, params) {
  const id = `agent-${nextRequest++}`;
  out({ id, method, params });
  return new Promise((ok, fail) => pending.set(id, { ok, fail }));
}

class Cancelled extends Error {}

const configOptions = (s) => [
  { id: 'model', name: 'Model', category: 'model', type: 'select', currentValue: s.model,
    options: [{ value: 'tern-fast', name: 'Tern Fast' }, { value: 'tern-deep', name: 'Tern Deep' }] },
  { id: 'effort', name: 'Effort', category: 'thought_level', type: 'select', currentValue: s.effort,
    options: [{ value: 'low', name: 'Low' }, { value: 'high', name: 'High' }] },
];

/** One prompt turn: the calls a scenario may make. */
class Turn {
  constructor(session, args) {
    this.session = session;
    this.r = rng(Number(args.seed ?? 7));
    this.delay = Number(args.delay ?? 60);
    this.args = args;
  }
  update(update) {
    this.check();
    out({ method: 'session/update', params: { sessionId: this.session.id, update } });
  }
  check() {
    if (this.session.cancelled) throw new Cancelled();
  }
  async wait(ms = this.delay) {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      this.check();
      await new Promise((ok) => setTimeout(ok, Math.min(50, Math.max(1, end - Date.now()))));
    }
    this.check();
  }
  async stream(text, kind = 'agent_message_chunk', chunk = 48) {
    for (let i = 0; i < text.length; ) {
      let end = Math.min(text.length, i + chunk);
      const code = text.charCodeAt(end - 1);
      if (code >= 0xd800 && code <= 0xdbff) end++;
      this.update({ sessionUpdate: kind, content: { type: 'text', text: text.slice(i, end) } });
      i = end;
      if (this.delay > 0) await this.wait();
    }
  }
  say = (text) => this.stream(text);
  think = (text) => this.stream(text, 'agent_thought_chunk');
  toolId = () => `tool-${this.session.id}-${++this.session.tools}`;

  async command(command, lines, { exitCode = 0, approve = false } = {}) {
    const toolCallId = this.toolId();
    const call = { toolCallId, title: command, kind: 'execute', rawInput: { command } };
    this.update({ sessionUpdate: 'tool_call', ...call, status: 'pending' });
    if (approve && !(await this.approve(call))) {
      this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: 'failed', rawOutput: { error: 'Rejected' } });
      return false;
    }
    this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: 'in_progress' });
    const all = outputLines(this.r, lines);
    const step = Math.max(1, Math.ceil(lines / 6));
    for (let n = step; n < lines; n += step) {
      await this.wait();
      const text = all.slice(0, n).join('\n');
      this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: 'in_progress', content: [{ type: 'content', content: { type: 'text', text } }] });
    }
    const stdout = all.join('\n');
    this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: exitCode === 0 ? 'completed' : 'failed',
      content: [{ type: 'content', content: { type: 'text', text: stdout } }], rawOutput: { exitCode, stdout, stderr: '' } });
    return true;
  }
  async approve(toolCall) {
    this.check();
    const result = await callClient('session/request_permission', { sessionId: this.session.id,
      toolCall: { ...toolCall, status: 'pending', content: [{ type: 'content', content: { type: 'text', text: `Run ${toolCall.title}` } }] },
      options: [{ optionId: 'allow-once', name: 'Allow once', kind: 'allow_once' },
        { optionId: 'allow-always', name: 'Allow for session', kind: 'allow_always' },
        { optionId: 'reject-once', name: 'Reject', kind: 'reject_once' }] });
    if (result?.outcome?.outcome === 'cancelled') throw new Cancelled();
    return String(result?.outcome?.optionId ?? '').startsWith('allow');
  }
  async edit(name, lines) {
    const root = resolve(this.session.cwd);
    const path = resolve(join(root, name));
    if (!path.startsWith(root + sep)) throw new Error('path outside the project');
    const toolCallId = this.toolId();
    const oldText = this.session.files.get(name) ?? null;
    const newText = codeBlock(this.r, lines).split('\n').slice(1, -1).join('\n') + '\n';
    const diff = [{ type: 'diff', path, oldText, newText }];
    this.update({ sessionUpdate: 'tool_call', toolCallId, title: `Edit ${name}`, kind: 'edit', status: 'in_progress', locations: [{ path }], rawInput: { path }, content: diff });
    await mkdir(dirname(path), { recursive: true });
    await writeFile(path, newText);
    this.session.files.set(name, newText);
    await this.wait();
    this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: 'completed', content: diff });
  }
  async tool(kind, title, rawInput, rawOutput) {
    const toolCallId = this.toolId();
    this.update({ sessionUpdate: 'tool_call', toolCallId, title, kind, status: 'pending', rawInput });
    await this.wait();
    this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: 'completed', rawOutput });
  }
  /** A real call of one of T3's own tools, shown as the providers show theirs. */
  async t3(name, input) {
    const toolCallId = this.toolId();
    this.update({ sessionUpdate: 'tool_call', toolCallId, title: `mcp__t3-code__${name}`, kind: 'other', status: 'in_progress', rawInput: input });
    const result = await this.session.mcp(name, input);
    this.update({ sessionUpdate: 'tool_call_update', toolCallId, status: result.isError ? 'failed' : 'completed', rawOutput: result.structuredContent ?? { content: result.content } });
    return result;
  }
  async question() {
    this.check();
    const answer = await callClient('elicitation/create', { sessionId: this.session.id, mode: 'form', message: 'Choose how to continue.',
      requestedSchema: { type: 'object', title: 'Next step', required: ['direction'], properties: {
        direction: { type: 'string', title: 'Direction', description: 'Which way should the tern fly?', enum: ['North (Recommended)', 'South', 'Stay'] } } } });
    if (answer?.action === 'cancel') throw new Cancelled();
    return answer;
  }
  async plan(names) {
    for (let done = 0; done <= names.length; done++) {
      this.update({ sessionUpdate: 'plan', entries: names.map((content, i) => ({ content, priority: 'medium', status: i < done ? 'completed' : i === done ? 'in_progress' : 'pending' })) });
      await this.wait();
    }
  }
}

const scenarios = {
  async stream(t) {
    await t.say(markdown(t.r, Number(t.args.bytes ?? 1500)));
  },
  async long(t) {
    t.delay = Number(t.args.delay ?? 5);
    await t.stream(markdown(t.r, Number(t.args.bytes ?? 60000)), 'agent_message_chunk', 1024);
  },
  async command(t) {
    await t.say('Running the checks.');
    await t.command('harbour check --all', Number(t.args.lines ?? 40));
    await t.command('harbour lint --strict', 6, { exitCode: 1 });
    await t.say('One check failed, the rest passed.');
  },
  async edit(t) {
    await t.say('Updating two files.');
    await t.edit('src/tide.ts', 12);
    await t.edit('src/buoy.ts', 6);
    await t.edit('src/tide.ts', 14);
    await t.say('Done editing.');
  },
  async reason(t) {
    await t.think(paragraph(t.r, 5));
    await t.say(sentence(t.r, 10));
  },
  async approval(t) {
    const ok = await t.command('harbour publish --dry-run', 5, { approve: true });
    await t.say(ok ? 'Approved and run.' : 'Not approved, skipped.');
  },
  async question(t) {
    const answer = await t.question();
    await t.say(`Answer received: ${answer?.action ?? 'none'} ${answer?.content?.direction ?? ''}`);
  },
  async plan(t) {
    await t.plan(['Survey the harbour', 'Mark the reef', 'Report']);
    await t.say('Plan finished.');
  },
  async tour(t) {
    await t.think(paragraph(t.r, 3));
    await t.say('Starting with a look around.');
    await t.tool('read', 'Read README.md', { path: 'README.md' }, { content: paragraph(t.r, 6) });
    await t.tool('search', 'Search tide', { pattern: 'tide', path: 'src' }, { matches: outputLines(t.r, 8) });
    await t.tool('fetch', 'Fetch tide table', { url: 'https://tides.example.invalid/table' }, { content: paragraph(t.r, 3) });
    await t.plan(['Edit', 'Check', 'Report']);
    await t.edit('src/wake.ts', 10);
    await t.command('harbour check --wake', 24);
    await t.say(markdown(t.r, 1200));
    t.update({ sessionUpdate: 'usage_update', used: 48000, size: 200000 });
  },
  // Many small items, to grow a real thread.
  async many(t) {
    t.delay = Number(t.args.delay ?? 4);
    for (let i = 0; i < Number(t.args.count ?? 60); i++) {
      if (i % 5 === 0) await t.stream(markdown(t.r, 500), 'agent_message_chunk', 4096);
      else if (i % 5 === 1) await t.command(`harbour step ${i}`, 12 + Math.floor(t.r() * 60));
      else if (i % 5 === 2) await t.edit(`src/step${i % 20}.ts`, 10);
      else if (i % 5 === 3) await t.tool('read', `Read src/step${i}.ts`, { path: `src/step${i}.ts` }, { content: codeBlock(t.r, 20) });
      else await t.stream(paragraph(t.r, 3), 'agent_thought_chunk', 4096);
    }
  },
  // Streams until it is cancelled or `ms` have passed: for interrupts, steering and queueing.
  async hold(t) {
    const end = Date.now() + Number(t.args.ms ?? 60000);
    while (Date.now() < end) {
      await t.stream(sentence(t.r, 6) + ' ', 'agent_message_chunk', 400);
      await t.wait(250);
    }
  },
  async fail() {
    throw new Error('Synthetic agent failure');
  },
  // Diagrams and formulas, of every usual kind.
  async draw(t) {
    const f = '`'.repeat(3);
    const d = (body) => `${f}mermaid\n${body}\n${f}\n\n`;
    await t.say('How the tide goes:\n\n' + d('graph TD\n  A[Start] --> B{High tide?}\n  B -->|yes| C[Sail]\n  B -->|no| D[Wait]\n  D --> B'));
    await t.say('Who talks to whom:\n\n' + d('sequenceDiagram\n  participant P as Phone\n  participant M as Machine\n  P->>M: Hello\n  M-->>P: Here is the thread\n  Note over P,M: They stay connected'));
    await t.say('Not a diagram:\n\n' + d('graph TD\n  A --> '));
    await t.say('And the height of a wave:\n\n' + f + 'math\nh(t) = \\int_0^t \\frac{\\sin(\\omega x)}{1 + x^2}\\,dx\n' + f + '\n\nDone.');
  },
  // Tables: two columns, a wide one with long words, and one that is too wide for a phone.
  async table(t) {
    await t.say(TABLES);
  },
  async echo(t) {
    await t.say('Noted: ' + sentence(t.r, 8));
  },
  // A substantial answer, a tool, then a short sign-off: the fold keeps the answer in view (T3 turnFoldReplies.ts).
  async signoff(t) {
    await t.say(markdown(t.r, Number(t.args.bytes ?? 1800)));
    await t.tool('read', 'Read NOTES.md', { path: 'NOTES.md' }, { content: paragraph(t.r, 2) });
    await t.say('Done.');
  },
  // A /goal message, as an agent without goals answers it.
  async goal(t) {
    await t.say('Goal noted.');
  },
  // Says a line, then works quietly until cancelled or `ms` have passed: a parent sending out helpers, a helper still at it.
  async wait(t) {
    await t.say(`${sentence(t.r, 6)} Working on it.`);
    await t.wait(Number(t.args.ms ?? 60000));
    await t.say('Finished: ' + sentence(t.r, 10));
  },
  // A multi-select question that needs at least `min` boxes (acp_titled_multiselect of T3's replay fixtures at 2fe9f932, MIT, see NOTICE).
  async choose(t) {
    t.check();
    const min = Number(t.args.min ?? 2);
    const answer = await callClient('elicitation/create', { sessionId: t.session.id, mode: 'form', message: 'Choose the areas to cover.',
      requestedSchema: { type: 'object', title: 'Survey areas', required: ['areas'], properties: {
        areas: { type: 'array', title: 'Areas', description: `Which areas should the survey cover? Pick at least ${min}.`, minItems: min,
          items: { anyOf: [{ const: 'north', title: 'North pier', description: 'Moorings and the old crane' },
            { const: 'reef', title: 'Outer reef', description: 'Markers and buoys' },
            { const: 'channel', title: 'Main channel' }, { const: 'slipway', title: 'Slipway' }] } } } } });
    if (answer?.action === 'cancel') throw new Cancelled();
    await t.say(`Surveying: ${(answer?.content?.areas ?? []).join(', ') || 'nothing'}.`);
  },
  // A T3 captain: it answers with `message_user`, hands the work to threads and says where it stands.
  async captain(t) {
    await t.t3('message_user', { message: 'On it. I am splitting this over four threads and will tell you when it is ready.' });
    await t.t3('user_status_update', { status: 'Spring release: checks running' });
    for (const [title, task] of CAPTAIN_TASKS) await t.t3('delegate_task', { title, task });
    await t.say('Everything is handed out. Nobody sees this line.');
  },
  async reply(t) {
    await t.wait(1500);
    await t.t3('message_user', { message: 'Noted. The release waits until the tide tables are checked. The rest goes on.' });
  },
  // A captain's own question, which its agent does not wait for.
  async ask(t) {
    await t.t3('message_user', { message: 'The store texts are ready in both languages.', question: {
      text: 'Publish the harbour app on Friday, or wait for the new tide tables?', choices: ['Publish on Friday', 'Wait for the tables'] } });
  },
  // Links to pull requests of the project's own repository (its git remote), and one of another repository.
  async pulls(t) {
    let repo = 'https://github.com/tern-sandbox/harbour';
    try {
      repo = execFileSync('git', ['remote', 'get-url', 'origin'], { cwd: t.session.cwd, encoding: 'utf8' }).trim().replace(/\.git$/, '');
    } catch {}
    await t.say([`Opened ${repo}/pull/38 for the tide table fix.`, '',
      `- Follow-up: [#41 Buoy colours](${repo}/pull/41)`, `- Review asked on ${repo}/pull/42#discussion_r1001`,
      `- Tracking issue: ${repo}/issues/7`, '- Upstream, not ours: https://github.com/example-org/elsewhere/pull/7', '',
      `The diff is at ${repo}/pull/38/files.`].join('\n'));
  },
};

const CAPTAIN_TASKS = [
  ['Check the tide tables', 'Compare the tide tables with last year, slowly. [tern:wait ms=10800000]'],
  ['Publish the preview', 'Publish a preview build of the harbour app. [tern:approval]'],
  ['Pick the launch area', 'Find out which area the launch covers. [tern:question]'],
  ['Write the release notes', 'Write the notes for the spring release. [tern:tour seed=6]'],
];

const TABLES = [
  'What changed:', '', '| Area | What it does now |', '|---|---|', '| Uploads | Keep going by themselves when the line comes back, and the message waits for them |',
  '| Pictures | Stay on the screen while they are zoomed |', '| `ChangesScreen.kt` | Folding a file no longer closes the app |', '',
  'Times:', '', '| Step | Before | After |', '|:--|--:|--:|', '| Open a thread | 840 ms | 210 ms |', '| Load the list | 1.9 s | 0.4 s |', '',
  'All of it:', '', '| Harbour | Moorings | Depth | Tide | Light | Master | Opened |', '|---|---|---|---|---|---|---|',
  '| Northern breakwater | 48 | 12 m | 3.4 m | Green, two flashes | Henrietta | 1897 |', '| Outer reef | 6 | 4 m | 2.9 m | Red | Bartholomew | 1954 |', '', 'Done.',
].join('\n');

function parseScenario(prompt) {
  const text = (prompt ?? []).map((b) => (b?.type === 'text' ? b.text : '')).join('\n');
  const all = [...text.matchAll(/\[tern:([a-z]+)((?:\s+[a-z]+=[\w.-]+)*)\s*\]/g)];
  const last = all.at(-1);
  if (!last && /^\s*\/goal\b/m.test(text)) return { name: 'goal', args: {} };
  if (!last || !scenarios[last[1]]) return { name: 'echo', args: {} };
  return { name: last[1], args: Object.fromEntries([...last[2].matchAll(/([a-z]+)=([\w.-]+)/g)].map((m) => [m[1], m[2]])) };
}

/** What T3 writes under a captain's message names the role: then the message may be plain words, and is answered as a captain does. */
function captainScenario(s, prompt) {
  const text = (prompt ?? []).map((b) => (b?.type === 'text' ? b.text : '')).join('\n');
  const briefed = text.includes("this thread's captain");
  const said = text.split(/\n\n?\[T3 Code:|You are this thread's captain/)[0];
  if (/\[tern:/.test(said)) return null;
  if (!briefed && !text.includes('[T3 Code: you are the captain')) return null;
  if (/only when a request finishes/.test(text)) return { name: 'echo', args: {} };
  return { name: /release/i.test(said) ? 'captain' : /ask/i.test(said) ? 'ask' : 'reply', args: {} };
}

async function prompt(params) {
  const s = sessions.get(params.sessionId);
  if (!s) throw new Error('unknown session');
  s.cancelled = false;
  running++;
  const { name, args } = captainScenario(s, params.prompt) ?? parseScenario(params.prompt);
  try {
    await scenarios[name](new Turn(s, args));
    return { stopReason: 'end_turn' };
  } catch (e) {
    if (e instanceof Cancelled) return { stopReason: 'cancelled' };
    throw e;
  } finally {
    running--;
  }
}

function open(params, id) {
  const s = { id, cwd: params.cwd, model: 'tern-fast', effort: 'low', cancelled: false, tools: 0, files: new Map(), mcp: mcpCaller(params.mcpServers) };
  sessions.set(id, s);
  return s;
}

const methods = {
  initialize: () => ({ protocolVersion: 1, agentInfo: { name: 'tern-fake-agent', title: 'Tern fake agent', version: '1' }, authMethods: [],
    agentCapabilities: { loadSession: true, mcpCapabilities: { http: true, sse: true }, promptCapabilities: { audio: false, embeddedContext: true, image: true } } }),
  authenticate: () => ({}),
  'session/new': (p) => {
    const s = open(p, `tern-${process.pid}-${Date.now().toString(36)}-${++sessionCounter}`);
    return { sessionId: s.id, configOptions: configOptions(s) };
  },
  'session/load': (p) => ({ configOptions: configOptions(open(p, p.sessionId)) }),
  'session/set_config_option': (p) => {
    const s = sessions.get(p.sessionId);
    if (p.configId === 'model') s.model = p.value;
    else if (p.configId === 'effort') s.effort = p.value;
    return { configOptions: configOptions(s) };
  },
  'session/set_mode': () => ({}),
  'session/prompt': prompt,
  'session/cancel': (p) => {
    const s = sessions.get(p.sessionId);
    if (s) s.cancelled = true;
  },
};

async function handle(msg) {
  if (msg.method === undefined) {
    const waiter = pending.get(msg.id);
    pending.delete(msg.id);
    if (waiter) msg.error ? waiter.fail(new Error(msg.error.message)) : waiter.ok(msg.result);
    return;
  }
  const fn = methods[msg.method];
  if (!fn) {
    if (msg.id !== undefined) out({ id: msg.id, error: { code: -32601, message: `Method not found: ${msg.method}` } });
    return;
  }
  try {
    const result = await fn(msg.params ?? {});
    if (msg.id !== undefined) out({ id: msg.id, result: result ?? {} });
  } catch (e) {
    if (msg.id !== undefined) out({ id: msg.id, error: { code: -32000, message: e.message } });
  } finally {
    armIdleExit();
  }
}

const input = createInterface({ input: process.stdin, crlfDelay: Infinity });
input.on('line', (line) => {
  armIdleExit();
  if (line.trim() === '') return;
  let msg;
  try {
    msg = JSON.parse(line);
  } catch {
    return;
  }
  void handle(msg);
});
input.on('close', () => process.exit(0));
