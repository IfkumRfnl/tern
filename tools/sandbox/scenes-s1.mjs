// A demo scene of wave 4, package S1 (tasks/WAVE4-2026-12-06.md): a helper's approval that the parent thread answers.
// The parent delegates a task whose run asks to run a command, and the request is left open. Synthetic data only.
// Usage, on the demo server (demo.ps1 up), with a pairing token of `sandbox.ps1 pair` in TERN_PAIRING:
//   node scenes-s1.mjs http://127.0.0.1:4785 <sandbox\projectsdemo>
import { createThread, ensureProjects, Follower, id, model, send } from './follow.mjs';
import { SandboxClient } from './rpc.mjs';

const [base, projectsDir] = process.argv.slice(2);
const credential = process.env.TERN_PAIRING;
delete process.env.TERN_PAIRING;

const client = new SandboxClient(base);
await client.pair(credential);
await client.connect();
const projects = await ensureProjects(client, base, projectsDir, { harbour: null, reef: null });

const threadId = await createThread(client, projects.reef, 'Approve from the parent');
const parent = new Follower(client, threadId);
await send(client, threadId, 'Publish the notes; a helper will ask first. [tern:wait ms=20000]');
await parent.until(() => parent.latestRun()?.status === 'running', 'run running');
const run = parent.latestRun();
const task = 'Publish the harbour notes. [tern:approval]';
await client.request('orchestration.dispatchCommand', { type: 'delegated_task.request', createdBy: 'agent', creationSource: 'mobile', commandId: id('cmd'),
  parentThreadId: threadId, parentRunId: run.id, parentNodeId: run.rootNodeId, task, title: 'Publish the notes', modelSelection: model,
  runtimeMode: 'approval-required', interactionMode: 'default' });
await parent.until(() => [...parent.subagents.values()].some((s) => s.prompt === task && s.childThreadId), 'helper');
const helper = [...parent.subagents.values()].find((s) => s.prompt === task);
const child = new Follower(client, helper.childThreadId, { keep: true });
await child.until(() => child.pendingSeen, 'approval pending');
child.close();
parent.close();
client.close();
console.log(`child-approval ${threadId} (helper ${helper.childThreadId})`);
process.exit(0);
