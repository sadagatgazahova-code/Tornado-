#!/usr/bin/env bash
set -euo pipefail

TOKEN="${GH_TOKEN:-${GITHUB_TOKEN:-}}"
if [ -z "$TOKEN" ]; then
  echo "Error: set GH_TOKEN or GITHUB_TOKEN environment variable before running this script." >&2
  exit 1
fi

AUTH_B64=$(printf "x-access-token:%s" "$TOKEN" | base64 -w 0 2>/dev/null || printf "x-access-token:%s" "$TOKEN" | base64 | tr -d '\n')

git -c "http.https://github.com/.extraheader=AUTHORIZATION: basic ${AUTH_B64}" push -u origin main

echo "Push complete! Check Actions at: https://github.com/sadagatgazahova-code/magflow-torrent/actions"
