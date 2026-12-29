# The same chats in T3 Code and in Tern

T3's own Android app and Tern beside each other, on one server with synthetic chats: T3's showcase threads, the sessions
its provider tests replay, its dev replay agent, and `kitchen.md`, a message with every kind of formatting. Nothing of a real
account is in it. All of it is on the build worker, in `~/t3`.

1. `setup.sh` (once): node, T3's sources and its release app for x86-64.
2. `replay-db.patch` on T3's sources has its replay tests keep their databases: in `apps/server`, `TERN_REPLAY_DB=~/t3/replay`
   for `vitest run replays`.
3. This folder with `tools/sandbox/{rpc,follow}.mjs` goes to `~/t3/tools/compare`. Then `server.sh seed` makes the server,
   and `start`, `stop`, `pair` (a code for one app) and `threads` (names and ids, for `shots.sh`) work on it.
4. `adb reverse tcp:4783 tcp:4785` on the cloud Android; each app pairs with `http://127.0.0.1:4783/pair#token=<code>`.
5. `shots.sh t3|tern <out> <threads.tsv> <names> [pages]` takes the same threads in either app.

The server deletes and makes `~/t3/base` anew with every `seed`; both apps have to pair again after it.
