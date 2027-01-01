// Loads T3's own modules at T3_REF (tools/oracle/T3_REF) from the copy staged by setup.ps1, in plain Node, without installing anything.
// providerClients.ts imports the provider packages, which setup.ps1 does not stage (vendor SDKs). It is replaced by a
// stub whose functions throw, so a session that needs one fails instead of giving a wrong answer.
import { readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

import { root, stage, T3_REF } from './ref.mjs';

export { root, T3_REF };
const STUBBED = /\/client-runtime\/src\/providerClients\.ts$/;

function exportedNames(source) {
  const names = new Set();
  for (const m of source.matchAll(/export\s+(?:const|function|class)\s+(\w+)/g)) names.add(m[1]);
  for (const m of source.matchAll(/export\s+(?:const\s+)?\{([^}]*)\}/g)) {
    for (const part of m[1].split(',')) {
      const name = part.trim();
      if (name !== '' && !name.startsWith('type ')) names.add(name.split(/\s+as\s+|\s*:\s*/).pop().trim());
    }
  }
  return [...names];
}

registerHooks({
  load(url, context, next) {
    if (!STUBBED.test(url)) return next(url, context);
    const names = exportedNames(readFileSync(fileURLToPath(url), 'utf8'));
    const source = names.map((n) => `export const ${n} = () => { throw new Error('${n} is not available in the oracle'); };`).join('\n');
    return { format: 'module', source, shortCircuit: true };
  },
});

/** A module of the stage by its path under packages/. */
export const load = (path) => import(pathToFileURL(join(stage, path)).href);
const effect = (name) => load(`client-runtime/node_modules/effect/dist/${name}.js`);
const state = (name) => load(`client-runtime/src/state/${name}.ts`);

export const contracts = { ...await load('contracts/src/baseSchemas.ts'), ...await load('contracts/src/orchestrationProject.ts'), ...await load('contracts/src/orchestrationV2.ts') };
export const [Schema, Effect, Option, Queue, Ref, Stream, SubscriptionRef, Scope, Exit, Arbitrary, DateTime] = await Promise.all(
  ['Schema', 'Effect', 'Option', 'Queue', 'Ref', 'Stream', 'SubscriptionRef', 'Scope', 'Exit', 'Arbitrary', 'DateTime'].map(effect));
export const { HttpClient, HttpClientResponse } = await effect('http/index');
export const reducer = await state('orchestrationV2Projection');
export const historyMerge = await state('threadHistoryMerge');
export const threads = await state('environmentThreads');
export const shell = await state('environmentShells');
export const ThreadHistoryController = await state('threadHistoryController');
export const ThreadSnapshotLoader = await state('threadSnapshotHttp');
export const ShellSnapshotLoader = await state('shellSnapshotHttp');
export const connectionModel = await load('client-runtime/src/connection/model.ts');
export const EnvironmentSupervisor = await load('client-runtime/src/connection/supervisor.ts');
export const Persistence = await load('client-runtime/src/platform/persistence.ts');
export const bounded = await load('shared/src/orchestrationV2BoundedSnapshot.ts');
export const bodies = await load('shared/src/orchestrationV2DedupedBodies.ts');
export const timeline = await load('shared/src/orchestrationV2Timeline.ts');

export const codecOf = (schema) => {
  const json = Schema.toCodecJson(schema);
  return { decode: Schema.decodeUnknownSync(json), encode: Schema.encodeUnknownSync(json) };
};
export const threadItem = codecOf(contracts.OrchestrationV2ThreadStreamItem);
export const shellItem = codecOf(contracts.OrchestrationV2ShellStreamItem);
export const projectionCodec = codecOf(contracts.OrchestrationV2ThreadProjection);
export const shellSnapshotCodec = codecOf(contracts.OrchestrationV2ShellSnapshot);
export const historyPageCodec = codecOf(contracts.OrchestrationV2ThreadHistoryPage);

/** Decoding may change its input (compact ids), so it always gets its own tree. */
export const decodeThreadItem = (raw) => threadItem.decode(JSON.parse(raw));
export const decodeShellItem = (raw) => shellItem.decode(JSON.parse(raw));
