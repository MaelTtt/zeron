#!/usr/bin/env bash
# Move the self-hosted server to a release of this fork.
#   ./update.sh              the version devices update to
#   ./update.sh v0.3.4001    a given release tag
#   ./update.sh --auto       what the timer runs: as no argument, but skips a
#                            version that already failed
# Each release lives in versions/<tag>; `current` points at the live one.
# data/ is backed up before a switch, and a release that doesn't come up
# healthy is rolled back.
set -euo pipefail

main() {
  cd "$(dirname "$(readlink -f "$0")")"
  set -a; . ./edge.env; set +a
  base="http://$EDGE_IP:$EDGE_PORT"
  link="${ZERON_DATA_DIR:-$HOME/.zeron}/selfhost.json"
  token="$(node -p 'JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")).token' "$link")"
  repo_url=https://github.com/MaelTtt/zeron.git
  feed=https://github.com/MaelTtt/zeron/releases/latest/download
  mkdir -p versions backups state

  exec 9>state/update.lock
  flock -n 9 || { echo "another update is running"; exit 0; }

  auto=0
  if [ "${1:-}" = "--auto" ]; then auto=1; shift; fi
  want="${1:-}"
  if [ -z "$want" ]; then
    want="$(curl -fsSL --max-time 30 "$feed/latest.txt" | tr -d '[:space:]')"
  fi
  want="v${want#v}"
  [[ "$want" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "not a release tag: $want" >&2; exit 1; }

  cur="$(basename "$(readlink current 2>/dev/null || echo none)")"
  if [ "$cur" = "$want" ]; then echo "server already on $want"; exit 0; fi
  if [ "$auto" = 1 ] && grep -qx "$want" state/failed 2>/dev/null; then
    echo "skipping $want: it failed before (run ./update.sh $want to retry)"; exit 0
  fi
  echo "server: $cur -> $want"

  dir="versions/$want"
  if [ ! -f "$dir/.ready" ]; then
    [ -d repo ] || git init --quiet --bare repo
    git -C repo fetch --quiet --depth 1 --filter=blob:none "$repo_url" "refs/tags/$want"
    rm -rf "$dir.tmp" && mkdir -p "$dir.tmp"
    git -C repo -c remote.origin.url="$repo_url" -c remote.origin.promisor=true \
      archive FETCH_HEAD edge apps/card-web/site selfhost | tar -x -C "$dir.tmp"
    (cd "$dir.tmp/edge" && npm ci --no-audit --no-fund --loglevel=error)
    node "$dir.tmp/selfhost/gen-config.mjs" "$dir.tmp" > "$dir.tmp/selfhost.jsonc"
    touch "$dir.tmp/.ready"
    rm -rf "$dir" && mv "$dir.tmp" "$dir"
  fi

  if [ -d data ]; then
    tar -czf "backups/data-${cur}-$(date +%Y%m%d-%H%M%S).tgz" data || [ $? = 1 ]
    ls -1t backups/data-*.tgz | tail -n +6 | xargs -r rm --
  fi

  switch_to "$want"
  if healthy; then
    sed -i "/^$want\$/d" state/failed 2>/dev/null || true
    for v in versions/*; do
      case "$(basename "$v")" in "$want"|"$cur") ;; *) rm -rf "$v" ;; esac
    done
    install -m 755 "$dir/selfhost/update.sh" update.sh.new && mv update.sh.new update.sh
    echo "server on $want, healthy at $base"
    exit 0
  fi

  echo "$want did not come up healthy" >&2
  journalctl --user -u zeron-edge.service -n 40 --no-pager >&2 || true
  echo "$want" >> state/failed
  if [ "$cur" != none ] && [ -d "versions/$cur" ]; then
    switch_to "$cur"
    if healthy; then echo "rolled back to $cur" >&2; else echo "$cur isn't healthy either" >&2; fi
  fi
  exit 1
}

status_of() {
  curl -sS --max-time 5 -o /dev/null -w '%{http_code}' -H @- "$base/plugin-keys" \
    <<<"Authorization: Bearer $1" 2>/dev/null || true
}

healthy() {
  for _ in $(seq 1 90); do
    [ "$(status_of "$token")" = 200 ] && return 0
    sleep 2
  done
  return 1
}

switch_to() {
  # wrangler reads secrets from .dev.vars beside its config.
  (umask 077; printf 'SELFHOST_TOKEN="%s"\n' "$token" > "versions/$1/.dev.vars")
  ln -sfn "versions/$1" current.new && mv -T current.new current
  systemctl --user restart zeron-edge.service
}

main "$@"
