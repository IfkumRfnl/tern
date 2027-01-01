// What seed.mjs and scenes.mjs share: ids, the fake agent's model, and a follower of one thread.
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export const id = (prefix) => `${prefix}-${randomUUID()}`;
export const model = { instanceId: 'ternFake', model: 'tern-fast' };
export const ENDED = new Set(['completed', 'failed', 'interrupted', 'cancelled', 'canceled', 'stopped', 'rolled_back']);
export const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));

/** Follows one thread: answers requests (unless `spec.keep`), and tells when its runs have ended. */
export class Follower {
  constructor(client, threadId, spec = {}) {
    Object.assign(this, { client, threadId, spec, runs: new Map(), answered: new Set(), waiters: [], items: new Map(), pendingSeen: false });
    this.projection = null;
    this.subagents = new Map();
    this.sub = client.call('orchestration.subscribeThread', { threadId, requestCompletionMarker: true }, (v) => this.onItem(v));
    this.sub.done.catch(() => {});
  }
  onItem(v) {
    if (v.kind === 'snapshot') {
      this.projection = v.projection;
      for (const r of v.projection.runs) this.runs.set(r.id, r);
      for (const r of v.projection.runtimeRequests) this.onRequest(r);
      for (const t of v.projection.turnItems) this.items.set(t.id, t.type);
      for (const s of v.projection.subagents ?? []) this.subagents.set(s.id, s);
    } else if (v.kind === 'event') {
      const e = v.event;
      if (e.type.startsWith('run.') && e.payload?.id) this.runs.set(e.payload.id, e.payload);
      if (e.type === 'runtime-request.updated') this.onRequest(e.payload);
      if (e.type === 'turn-item.updated') this.items.set(e.payload.id, e.payload.type);
      if (e.type === 'subagent.updated') this.subagents.set(e.payload.id, e.payload);
    }
    this.waiters.forEach((w) => w());
  }
  onRequest(r) {
    if (r.status !== 'pending' || this.answered.has(r.id)) return;
    this.pendingSeen = true;
    if (this.spec.keep) return;
    this.answered.add(r.id);
    const answers = r.kind === 'user_input' || r.kind === 'user-input';
    setTimeout(() => this.respond(r, answers), 300);
  }
  respond(r, question) {
    this.client.request('orchestration.dispatchCommand', { type: 'runtime-request.respond', commandId: id('cmd'), threadId: this.threadId, requestId: r.id,
      ...(question ? { answers: this.spec.answers ?? { direction: 'North (Recommended)' } } : { decision: this.spec.decision ?? 'accept' }) })
      .catch((e) => console.log(`  respond failed (${r.kind}): ${e.message}`));
  }
  statuses() { return [...this.runs.values()].map((r) => r.status); }
  latestRun() { return [...this.runs.values()].sort((a, b) => (a.ordinal ?? 0) - (b.ordinal ?? 0)).at(-1); }
  idle() { return this.runs.size > 0 && this.statuses().every((s) => ENDED.has(s)); }
  until(test, what, ms = 180000) {
    return new Promise((ok, fail) => {
      const timer = setTimeout(() => fail(new Error(`timeout: ${what}; runs ${JSON.stringify(this.statuses())}`)), ms);
      const check = () => { if (test()) { clearTimeout(timer); this.waiters = this.waiters.filter((w) => w !== check); ok(); } };
      this.waiters.push(check);
      check();
    });
  }
  close() { this.client.interrupt(this.sub.id); }
}

export async function createThread(client, projectId, title, extra = {}) {
  const threadId = id('thread');
  await client.request('orchestration.dispatchCommand', { type: 'thread.create', createdBy: 'user', creationSource: 'mobile', commandId: id('cmd'), threadId, projectId,
    title, modelSelection: model, runtimeMode: 'approval-required', interactionMode: 'default', branch: null, worktreePath: null, ...extra });
  return threadId;
}

export function send(client, threadId, text, more = {}) {
  return client.request('orchestration.dispatchCommand', { type: 'message.dispatch', createdBy: 'user', creationSource: 'mobile', commandId: id('cmd'), threadId,
    messageId: id('msg'), text, attachments: [], modelSelection: model, dispatchMode: { type: 'start_immediately' }, ...more });
}

/** A synthetic git repository `name` under `projectsDir`; `remote`: its origin, set once. */
export function makeRepo(projectsDir, name, remote) {
  const dir = join(projectsDir, name);
  const git = (...a) => execFileSync('git', ['-c', 'user.name=Sandbox', '-c', 'user.email=sandbox@example.invalid', ...a], { cwd: dir, stdio: 'ignore' });
  if (!existsSync(join(dir, '.git'))) {
    mkdirSync(join(dir, 'src'), { recursive: true });
    writeFileSync(join(dir, 'README.md'), `# ${name}\n\nA synthetic project for tests.\n`);
    writeFileSync(join(dir, 'src', 'tide.ts'), 'export const tide = 1;\n');
    git('init', '-b', 'main');
    git('add', '-A');
    git('commit', '-m', 'Synthetic start');
    // For what the server commits there by itself: the sandbox has no Git settings of its own.
    git('config', 'user.name', 'Sandbox');
    git('config', 'user.email', 'sandbox@example.invalid');
  }
  if (remote) {
    try { git('remote', 'add', 'origin', remote); } catch {}
  }
  return dir;
}

/** The projects `names` ({ name: remote | null }), made when missing; their ids by name. */
export async function ensureProjects(client, base, projectsDir, names = { harbour: null, reef: null }) {
  const res = await fetch(`${base}/api/projects`, { headers: { authorization: `Bearer ${client.bearer}` } });
  const known = res.ok ? (await res.json()).projects ?? [] : [];
  const out = {};
  for (const [name, remote] of Object.entries(names)) {
    const workspaceRoot = makeRepo(projectsDir, name, remote);
    const found = known.find((p) => p.title === name);
    if (found) { out[name] = found.id ?? found.projectId; continue; }
    out[name] = id('project');
    await client.request('projects.mutate', { type: 'project.create', commandId: id('cmd'), projectId: out[name], title: name, workspaceRoot, defaultModelSelection: model });
  }
  return out;
}
