#!/usr/bin/env bash
# Pictures of the same threads of the comparison server in one app, through the device tool, so that they show in the Device panel.
#   DEVICE=<agent-device command> tools/compare/shots.sh <t3|tern> <out dir> <threads.tsv> <regex on the name> [pages, 1]
# A thread opens at its end; each further page is one screen older. threads.tsv: name, thread id (server.sh threads).
set -uo pipefail
app=$1 out=$2 list=$3 want=$4 pages=${5:-1}; mkdir -p "$out"
env=$(head -1 "$list")
case $app in
  t3) pkg=com.t3tools.t3code; link="t3code://threads/$env" ;;
  tern) pkg=dev.terncode.android.debug; link="tern://thread/$env" ;;
esac
d() { MSYS_NO_PATHCONV=1 "$DEVICE" "$@" < /dev/null 2>&1; }
tail -n +2 "$list" | grep -iE "$want" | while IFS=$'\t' read -r name enc; do
  d open "$pkg" "$link/$enc" --no-snapshot | grep -i error
  sleep "${WAIT:-2.5}"
  for ((p = 0; p < pages; p++)); do
    [ $p = 0 ] || { d scroll up 0.7 | grep -i error; sleep .6; }
    d screenshot "$out/$name.$p.$app.png" | grep -i error
  done
  echo "$name"
done
