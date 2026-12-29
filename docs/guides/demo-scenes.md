# Demo scenes: T3's test cases on our app

Threads that show, at once and without real agents, what the wave of 2026-12-05 added: agents, a question waiting in a
helper, a goal, a long history, pictures, pull request links, a multi-select question, workflows. Synthetic data only.

## The one command

```
pwsh tools\sandbox\demo.ps1
```

About a minute the first time (and after a restart of the PC). It downloads the T3 nightly of main 2fe9f932
(`0.1.14-nightly.20261205.5766`, checksum checked) if missing, starts it as the isolated **demo** server on 127.0.0.1:4785
(own home `sandbox\t3homedemo`, loopback only, no T3 Connect, the fake agent as its only provider), seeds the scenes, starts
the **scene proxy** on 127.0.0.1:4783, and prints a pairing link. Run again, it only makes sure of the proxy.

| | |
|---|---|
| `demo.ps1 -Fresh` | throw the demo data away, seed again |
| `demo.ps1 pair` | another pairing link (15 minutes, one use) |
| `demo.ps1 stop` | stop proxy and server; the next `demo.ps1` seeds anew (a working helper and an open question do not outlive the server) |

The ordinary sandbox (`sandbox.ps1 start`) also listens on 4783: stop it first; `demo.ps1` refuses otherwise.

## The phone

1. `adb reverse tcp:4783 tcp:4783`.
2. Debug app (`dev.terncode.android.debug`), add a machine, paste the printed `http://127.0.0.1:4783/pair#token=...`.
   It is "Tern sandbox DEMO". Nothing else is needed: the debug app only knows 127.0.0.1:4783.

## What is there

| Thread (project) | Shows | Made by |
|---|---|---|
| Survey with helpers (harbour) | agents pill "1/2" and sheet: **Chart the north pier** working (Codex, gpt-5.6-luna, for 3 hours), **Read the buoy log** completed (Claude, claude-sonnet-4-6); each opens its thread | two `delegated_task.request`s while the parent runs |
| Plan the route (reef) | needs input: "Open question from Ask which way to sail", the helper's question left open | a delegated task whose run asks |
| Tidy the pier docs (reef) | goal bar: Goal paused, 182,400 of 500,000 tokens, 21 minutes, 3 checks; Resume and Clear | the proxy (below) |
| Long voyage log (harbour) | 21 turns (23 user messages), 879 items: a 400-item turn early on, two answered questions, two steers, answers followed by a short "Done." sign-off, then twelve more turns: Load earlier, folds, search jumps | prompts in order, a steer sent into a running run (`steer_active`) |
| Photos of the pier (reef) | one message with four pictures (480x320, told apart by hue and stripes) | `attachments.createUploadUrl`, upload, `message.dispatch` |
| Pull request links (harbour) | links to `tern-sandbox/harbour` pull requests 38, 41, 42 (a comment anchor, `/files`), issue 7, and `example-org/elsewhere/pull/7`, which is not a project's | harbour's git remote is `https://github.com/tern-sandbox/harbour.git` (made up) |
| Pick survey areas (reef) | multi-select question, at least 2 of 4 (`minSelections: 2`), left open | ACP elicitation with `minItems: 2` (T3 fixture `acp_titled_multiselect`) |
| Workflows | **Tidy the harbour notes** paused at a failed step, **Release the reef charts** waiting on a question (Ship / Hold, Hold needs a reason), **Count the buoys** completed | `tools\sandbox\workflows\demo.ts`, started with T3's `t3 workflow start` |

Everything but two things is the real server at T3 main: its commands, its projections, its paging. The fake agent
(`tools\sandbox\fake-agent.mjs`, ACP) cannot make Codex or Claude agents, and only Codex and Claude have goals. For those,
the scene proxy (`scene-proxy.mjs`, `scene-patch.mjs`) passes everything through byte for byte (pairing, DPoP, uploads) and
changes only, in what the server sends: the `driver` and model of the two agents of "Survey with helpers", and `goal` on the
provider threads and the summary row of "Tidy the pier docs". The ids are in `sandbox\scenesdemo.json`. Resume and Clear
send `/goal resume` and `/goal clear` as T3 does; the proxy changes the goal it reports, the message goes to the fake agent,
which answers "Goal noted.".

Not real: the pull request pages. The demo server has no GitHub sign-in, so a PR page shows what T3 shows without access.
Nothing is fetched from `tern-sandbox/harbour` (`sandbox.ps1 net` with `TERN_SANDBOX=demo` listed no remote connection).

## Checked (2026-12-05)

- `data:net` `LiveTest` (5 tests: pairing with DPoP, inbox, the longest thread and its older pages, stream/approve/ask, gaps)
  through the proxy against the demo server: 5 passed (`tools\sandbox\build\livetest-via-proxy.txt`). They add threads of
  their own; `demo.ps1 -Fresh` removes them.
- `node --test tools\sandbox\scene-patch.test.mjs`: 8 passed (patching, compact ids, `/goal`, frames).
- Not checked: the phone.
