// Verifies proofs with T3's own code (packages/shared/src/dpop.ts at T3_REF, staged by tools/oracle/setup.ps1).
//   node verify-dpop.mjs <packages/shared>      stdin: JSON [{proof, method, url, now, thumbprint?, token?}]
//   stdout: JSON [{ok, code?, thumbprint?}], and T3's approval code for each accepted key
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const load = (path) => import(pathToFileURL(path).href);
const shared = process.argv[2];
const { verifyDpopProof } = await load(join(shared, 'src/dpop.ts'));
const { connectDeviceVerificationCode } = await load(join(shared, '..', 'contracts/src/auth.ts'));
const cases = JSON.parse(readFileSync(0, 'utf8'));
process.stdout.write(JSON.stringify(cases.map((c) => {
  const result = verifyDpopProof({
    proof: c.proof, method: c.method, url: c.url, nowEpochSeconds: c.now,
    ...(c.thumbprint ? { expectedThumbprint: c.thumbprint } : {}),
    ...(c.token ? { expectedAccessToken: c.token } : {}),
  });
  return result.ok ? { ok: true, thumbprint: result.thumbprint, approval: connectDeviceVerificationCode(result.thumbprint) } : { ok: false, code: result.code };
})));
