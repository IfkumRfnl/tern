// Seeds the isolated server: synthetic projects, and threads whose activity comes from the fake agent.
// Usage: node seed.mjs <base> <projectsDir> [scenario...]   with the pairing token in TERN_PAIRING.
import { createThread, ensureProjects, Follower, id, model, send } from './follow.mjs';
import { SandboxClient } from './rpc.mjs';

const [base, projectsDir, ...wanted] = process.argv.slice(2);
const credential = process.env.TERN_PAIRING;
delete process.env.TERN_PAIRING;

// keep: leave the approval or question pending. after: what to do once the run is visible.
const THREADS = [
  { name: 'stream', project: 'harbour', title: 'Streaming answer', prompts: ['[tern:stream bytes=2500 delay=40]'] },
  { name: 'command', project: 'harbour', title: 'Commands with output', prompts: ['[tern:command lines=120]'] },
  { name: 'edit', project: 'harbour', title: 'File edits', prompts: ['[tern:edit]', '[tern:edit seed=9]'] },
  { name: 'reason', project: 'harbour', title: 'Reasoning', prompts: ['[tern:reason]'] },
  { name: 'approval', project: 'reef', title: 'Approved command', prompts: ['[tern:approval]'], decision: 'accept' },
  { name: 'decline', project: 'reef', title: 'Declined command', prompts: ['[tern:approval]'], decision: 'decline' },
  { name: 'question', project: 'reef', title: 'Answered question', prompts: ['[tern:question]'] },
  { name: 'plan', project: 'reef', title: 'Plan', prompts: ['[tern:plan]'] },
  { name: 'tour', project: 'harbour', title: 'A bit of everything', prompts: ['[tern:tour]', '[tern:echo]', '[tern:tour seed=21]'] },
  { name: 'resume', project: 'reef', title: 'Agent restarted between turns', prompts: ['[tern:echo]', '[tern:echo]'], pauseBetween: 18000 },
  { name: 'long', project: 'harbour', title: 'Long messages', prompts: ['[tern:long bytes=90000]', '[tern:long bytes=40000 seed=3]'] },
  { name: 'fail', project: 'reef', title: 'Failed run', prompts: ['[tern:fail]'] },
  { name: 'interrupt', project: 'reef', title: 'Stopped run', prompts: ['[tern:hold ms=60000]'], interruptAfter: 2500 },
  { name: 'many', project: 'harbour', title: 'Many items', prompts: ['[tern:many count=120]', '[tern:many count=120 seed=5]'] },
  { name: 'pending-approval', project: 'reef', title: 'Waiting for approval', prompts: ['[tern:approval]'], keep: true },
  { name: 'pending-question', project: 'reef', title: 'Waiting for an answer', prompts: ['[tern:question]'], keep: true },
];


async function runThread(client, projectId, spec) {
  const threadId = await createThread(client, projectId, spec.title);
  const f = new Follower(client, threadId, spec);
  for (const [i, text] of spec.prompts.entries()) {
    if (i > 0 && spec.pauseBetween) await new Promise((ok) => setTimeout(ok, spec.pauseBetween));
    await send(client, threadId, `Please go on. ${text}`);
    await f.until(() => f.runs.size > i, 'run started');
    if (spec.keep) { await f.until(() => f.pendingSeen, 'pending request'); break; }
    if (spec.interruptAfter) {
      await new Promise((ok) => setTimeout(ok, spec.interruptAfter));
      const runId = f.latestRun().id;
      await client.request('orchestration.dispatchCommand', { type: 'run.interrupt', commandId: id('cmd'), threadId, runId });
    }
    await f.until(() => f.idle(), 'run ended');
  }
  f.close();
  const types = {};
  for (const t of f.items.values()) types[t] = (types[t] ?? 0) + 1;
  console.log(`${spec.name} ${threadId} runs=${f.statuses()} items=${JSON.stringify(types)}`);
}

const client = new SandboxClient(base);
await client.pair(credential);
await client.connect();
const projects = await ensureProjects(client, base, projectsDir);
let failed = 0;
if (wanted.includes('bulk-settled')) {
  for (let i = 0; i < 60; i++) {
    const threadId = id('thread');
    await client.request('orchestration.dispatchCommand', { type: 'thread.create', createdBy: 'user', creationSource: 'mobile', commandId: id('cmd'), threadId, projectId: projects.reef,
      title: `Settled ${i + 1}`, modelSelection: model, runtimeMode: 'approval-required', interactionMode: 'default', branch: null, worktreePath: null });
    await client.request('orchestration.dispatchCommand', { type: 'thread.settle', commandId: id('cmd'), threadId });
  }
  console.log('bulk-settled 60 threads');
}
for (const spec of THREADS) {
  if (wanted.length > 0 && !wanted.includes(spec.name)) continue;
  try {
    await runThread(client, projects[spec.project], spec);
  } catch (e) {
    failed++;
    console.log(`${spec.name} FAILED ${e.message}`);
  }
}
client.close();
process.exit(failed === 0 ? 0 : 1);
