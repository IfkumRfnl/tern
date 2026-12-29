// Starts the live chats on the comparison server: T3's dev replay agent under its own scenarios, and the formatting chat.
// Usage: TERN_PAIRING=<token> node seed.mjs <base url> <projects dir>
import { readFileSync } from 'node:fs';
import { createThread, ensureProjects, Follower, send } from './follow.mjs';
import { SandboxClient } from './rpc.mjs';

const [base, projectsDir] = process.argv.slice(2);
const client = new SandboxClient(base);
await client.pair(process.env.TERN_PAIRING);
await client.connect();
const { replay } = await ensureProjects(client, base, projectsDir, { replay: 'https://github.com/tern-sandbox/harbour.git' });
const on = (instanceId, model) => ({ instanceId, model });
const said = readFileSync(new URL('./user.md', import.meta.url), 'utf8');
const CHATS = [
  ['Formatting', on('fast', 'kitchen'), [said]],
  ['Showcase', on('fast', 'showcase'), ['Give me a short tour and add a clamp helper.']],
  ['Plan and reads', on('fast', 'todo-list'), ['Read the project and plan the work.']],
  ['Write approval, waiting', on('fast', 'approval'), ['Write the file.'], { keep: true }],
  ['Question, waiting', on('fast', 'question'), ['Ask me what you need.'], { keep: true }],
  ['Command output', on('fast', 'command-output'), ['Run the command.']],
  ['Heavy turn', on('fast', 'bench-heavy'), ['Square the helpers.', 'Once more.']],
  ['Subagents', on('v2', 'subagents'), ['Split this over five agents.']],
  ['Background shell', on('v2', 'background-shell'), ['Start the dev server.']],
];
const wanted = process.argv.slice(4);
await Promise.all(CHATS.filter(([t]) => !wanted.length || wanted.includes(t)).map(async ([title, model, prompts, spec]) => {
  try {
    const id = await createThread(client, replay, title, { modelSelection: model, runtimeMode: 'approval-required' });
    const f = new Follower(client, id, { decision: 'accept', ...spec });
    for (const [i, text] of prompts.entries()) {
      await send(client, id, text, { modelSelection: model });
      await f.until(() => f.runs.size > i && (f.idle() || spec?.keep && f.pendingSeen), title, 60000);
    }
    console.log(title, f.statuses().join(' '), id);
  } catch (e) { console.log(title, 'FAILED', e.message); }
}));
client.close();
process.exit(0);
