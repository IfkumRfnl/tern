// The one T3 commit every golden is made from (tools/oracle/T3_REF). setup.ps1 stages that commit with `git archive`
// and leaves its id beside the copy; nothing runs against a stage of another commit.
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
export const T3_REF = readFileSync(join(root, 'tools', 'oracle', 'T3_REF'), 'utf8').trim();
// The toolchain lies beside the main checkout, also for a worktree (as in scripts/env.ps1).
const main = dirname(execFileSync('git', ['-C', root, 'rev-parse', '--path-format=absolute', '--git-common-dir'], { encoding: 'utf8' }).trim());
export const stage = join(main, 'tools', 'toolchain', 'oracle', 'packages');
const staged = (() => {
  try { return readFileSync(join(main, 'tools', 'toolchain', 'oracle', 'T3_REF'), 'utf8').trim(); } catch { return 'nothing'; }
})();
if (staged !== T3_REF) throw new Error(`the oracle stage holds ${staged}, not ${T3_REF}: run tools/oracle/setup.ps1`);
