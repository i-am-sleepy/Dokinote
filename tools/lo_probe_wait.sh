#!/usr/bin/env bash
# Wait for the lo-source-build-probe run of the current commit (up to ~4 min per call; call again if it is still running)
# and print the published log. Usage: GH_TOKEN=<token> tools/lo_probe_wait.sh
set -u
REPO="i-am-sleepy/Dokinote"
SHA="$(git rev-parse HEAD)"
api() { curl -s -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" "https://api.github.com/repos/$REPO$1"; }
for i in $(seq 1 12); do
  r=$(api "/actions/runs?per_page=30" | python3 -c '
import sys,json
sha=sys.argv[1]; d=json.load(sys.stdin)
for w in d.get("workflow_runs",[]):
    if w["head_sha"]==sha and w["name"]=="lo-source-build-probe":
        print(w["status"],w["conclusion"]); break
else: print("queued-or-missing none")' "$SHA")
  echo "$(date +%T) $r"
  case "$r" in completed*) break;; esac
  sleep 20
done
echo "== log"
curl -s -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github.raw" "https://api.github.com/repos/$REPO/contents/latest.txt?ref=ci-log-lo-probe" | tail -n "${1:-60}"
