#!/usr/bin/env bash
# On the build worker: the comparison server. ~/t3 has T3's checkout (src), node and the recorded sessions (replay).
#   server.sh seed   a new server with T3's showcase threads, its recorded sessions, the replay agent and the formatting chat
#   server.sh start | stop | pair | threads (the machine's id, then a name and the id of every thread, as in a link)
set -euo pipefail
. ~/t3/env.sh; unset npm_config_store_dir
base=~/t3/base; here=$(cd "$(dirname "$0")" && pwd); port=4785; bin=~/t3/src/apps/server/src/bin.ts
stop() { if [ -f ~/t3/server.pid ]; then kill "$(cat ~/t3/server.pid)" 2>/dev/null || true; for _ in $(seq 40); do kill -0 "$(cat ~/t3/server.pid)" 2>/dev/null || break; sleep .25; done; rm -f ~/t3/server.pid; fi; }
start() {
  mkdir -p ~/t3/home
  (cd ~/t3/src; HOME=$HOME/t3/home setsid nohup node $bin serve --host 127.0.0.1 --port $port --base-dir $base --no-browser --log-level warn > ~/t3/server.log 2>&1 & echo $! > ~/t3/server.pid)
  for _ in $(seq 120); do [ "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:$port/.well-known/t3/environment)" = 200 ] && return 0; sleep .5; done
  tail -20 ~/t3/server.log; return 1
}
pair() { (cd ~/t3/src; NO_COLOR=1 HOME=$HOME/t3/home node $bin auth pairing create --base-dir $base --json) | grep -o '"credential": *"[^"]*"' | cut -d'"' -f4; }
case ${1:-} in
  stop) stop ;;
  start) stop; start ;;
  pair) pair ;;
  threads)
    cat $base/userdata/environment-id; echo
    node -e "
      const { DatabaseSync } = require('node:sqlite'); const db = new DatabaseSync(process.argv[1], { readOnly: true });
      for (const r of db.prepare('SELECT thread_id, title FROM orchestration_v2_projection_threads WHERE deleted_at IS NULL ORDER BY title').all())
        console.log(r.title.replace(/[^a-z0-9]+/gi, '-').toLowerCase() + '\t' + encodeURIComponent(r.thread_id));" $base/userdata/statev2.sqlite 2>/dev/null ;;
  seed)
    stop; rm -rf $base; mkdir -p $base/userdata $base/projects
    node "$here/agent.mjs" ~/t3/src "$here" > $base/userdata/settings.json
    start
    (cd ~/t3/src; node -e "import('./scripts/mobile-showcase-environment.ts').then(m => m.seedShowcaseEnvironment({ baseDir: process.argv[1] })).then(() => console.log('showcase seeded'))" $base)
    stop
    node "$here/merge.mjs" ~/t3/replay $base/userdata/statev2.sqlite $base/projects
    start
    TERN_PAIRING=$(pair) node "$here/seed.mjs" http://127.0.0.1:$port $base/projects ;;
  *) echo "seed, start, stop, pair or threads"; exit 2 ;;
esac
