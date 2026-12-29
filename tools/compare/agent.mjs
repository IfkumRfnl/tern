// Puts T3's dev replay agent, with the formatting chat added as a scenario, next to the original, and prints the server's
// settings with it as two providers: "fast" (no waiting) and "v2" (subagents, background shells).
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const [src, here] = process.argv.slice(2);
const dir = join(src, 'apps/server/scripts');
const lines = [
  { type: 'transcript_start', provider: 'acpRegistry', protocol: 'acp.ndjson-jsonrpc', version: '1', scenario: 'kitchen' },
  { type: 'expect_outbound', frame: { kind: 'request', method: 'session/prompt', params: '<any>' } },
  { type: 'emit_inbound', frame: { kind: 'notification', method: 'session/update', params: { sessionId: 's', update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: readFileSync(join(here, 'kitchen.md'), 'utf8') } } } } },
  { type: 'emit_inbound', frame: { kind: 'response', method: 'session/prompt', result: { stopReason: 'end_turn' } } },
];
writeFileSync(join(dir, 'dev-replay/kitchen_transcript.ndjson'), lines.map((l) => JSON.stringify(l)).join('\n') + '\n');
const agent = readFileSync(join(dir, 'dev-replay-agent.ts'), 'utf8');
const list = 'export const SCENARIOS = [\n';
if (!agent.includes(list)) throw new Error('T3 changed the list of scenarios');
writeFileSync(join(dir, 'dev-replay-agent-compare.ts'), agent.replace(list, `${list}  { id: "kitchen", name: "Formatting", file: "./dev-replay/kitchen_transcript.ndjson" },\n`));
const instance = (displayName, args, environment) => ({ driver: 'acpRegistry', displayName, enabled: true, environment, config: { source: 'local', commandPath: process.execPath, commandArgs: [join(dir, 'dev-replay-agent-compare.ts'), ...args] } });
console.log(JSON.stringify({ providerInstances: { fast: instance('Replay', [], [{ name: 'T3_DEV_REPLAY_MAX_DELAY_MS', value: '0' }]), v2: instance('Replay v2', ['--acp-v2'], []) } }, null, 2));
