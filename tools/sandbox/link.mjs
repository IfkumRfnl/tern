// Prints a one-use code that another isolated server can link to this one with, and the id of the project "reef".
import { SandboxClient } from './rpc.mjs';

const client = new SandboxClient(process.argv[2]);
await client.pair(process.env.TERN_PAIRING);
await client.connect();
await client.request('server.updateSettings', { patch: { linkedEnvironmentsEnabled: true } });
const made = await fetch(`${process.argv[2]}/api/auth/pairing-token`, {
  method: 'POST', headers: { authorization: `Bearer ${client.bearer}`, 'content-type': 'application/json' },
  body: JSON.stringify({ label: 'T3 Code link', access: 'auto', purpose: 'peer-link' }),
});
if (!made.ok) throw new Error(`pairing token: ${made.status} ${await made.text()}`);
let projects = [];
const shell = client.call('orchestration.subscribeShell', {}, (v) => { if (v.kind === 'snapshot') projects = v.snapshot.projects; });
while (projects.length === 0) await new Promise((r) => setTimeout(r, 100));
client.interrupt(shell.id);
console.log(JSON.stringify({ code: (await made.json()).credential, project: projects.find((p) => p.title === 'reef').id }));
client.close();
process.exit(0);
