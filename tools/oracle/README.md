# The oracle: T3's own code as the source of expected values

Everything here runs T3 Code's TypeScript (MIT) in plain Node 26 against one commit, `tools/oracle/T3_REF`
(the newest nightly when it was last moved). Goldens are committed; Kotlin tests need no Node.

```
tools\newest-t3.ps1    # the newest nightly: moves T3_REF, stages it and makes every golden anew
scripts\g.ps1 -Exec pwsh -NoProfile -File tools\oracle\setup.ps1    # once per T3_REF: stage and install
scripts\g.ps1 -Exec pwsh -NoProfile -File tools\oracle\golden.ps1   # regenerate every golden
```

## Staging

`setup.ps1` takes the files from `git -C .t3ref archive <T3_REF>`, so any commit in the clone can be staged without
a checkout. The `.t3ref` working tree is never touched. It stages `contracts`, `shared`, `client-runtime`, `provider-core`
and the `source-control-*` host packages, installs their locked dependencies with scripts off, and writes the commit
id to `tools/toolchain/oracle/T3_REF` last. `lib/ref.mjs` refuses to run against a stage of another commit.
`providerClients.ts` is the only stub left: the provider packages bring vendor SDKs. A session that needs it fails.

## What it writes

| Output | From |
|---|---|
| `fixtures/golden/*.items.json`, `stream-tools.session.json`, `fields.json` | `run.mjs`: T3's decoder and reducer over recordings |
| `fixtures/core/**` | `goldens.mjs`: the sync core's sessions (thread, shell, recorded, random) |

T3's own unit tests are not recorded or replayed here (the user's rule, 2026-12-05: only critical, high-signal tests of our own).

## Moving `.t3ref` itself to a newer commit

The oracle no longer needs it. What still reads the `.t3ref` working tree, and would move with it:
`tools/parity/{lib,check,find,gen-rpc,overrides}.mjs` (the RPC and screen parity lists) and the skip-if-missing check
in `core/markdown` TableTest (`apps/mobile/src/lib/highlights.generated.ts`). `tools/parity/gen_t3tools.py` already
reads `origin/main` with `git show`. The rest of a full bump:

1. `tools\newest-t3.ps1`; read the golden diff; `core:protocol`, `core:sync`, `core:testing`. The clone is only fetched.
2. The live tests against the sandbox, which runs the newest nightly by itself.
3. Record `fixtures/sessions` and `fixtures/frames` anew from that sandbox: `:cli:installDist`, then `tern pair <token of sandbox.ps1 pair>`,
   `tern record all`, `tern probe all`; then step 1's goldens and tests again. This is how it came out (2027-01-02) that a
   server bundles frames into an array.
4. Ported Kotlin files name the commit they follow in their header; each moves only once it is checked against
   `git -C .t3ref diff <old>..<new> -- <its T3 file>`.
