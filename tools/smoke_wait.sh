#!/usr/bin/env bash
# Wait for the "PDF smoke test" run of the current commit; prints its result. Screenshots are on branch ci-shots-<branch>
# (raw files: https://raw.githubusercontent.com/i-am-sleepy/Dokinote/<ci-shots-branch>/<name>.png, text dumps *.txt).
# Usage: GH_TOKEN=<token> tools/smoke_wait.sh [branch]
set -u
REPO="i-am-sleepy/Dokinote"
BR="${1:-$(git branch --show-current)}"
SHA="$(git rev-parse HEAD)"
ENC="$(python3 -c 'import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=""))' "$BR")"
for i in $(seq 1 60); do
  r=$(curl -s -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/$REPO/actions/runs?branch=$ENC&per_page=10" | python3 -c '
import sys,json
sha=sys.argv[1]; d=json.load(sys.stdin)
for w in d.get("workflow_runs",[]):
    if w["head_sha"]==sha and w["name"]=="PDF smoke test":
        print(w["status"],w["conclusion"],w["id"]); break
else: print("queued-or-missing none 0")' "$SHA")
  echo "$(date +%T) $r"
  case "$r" in completed*) break;; esac
  sleep 30
done
