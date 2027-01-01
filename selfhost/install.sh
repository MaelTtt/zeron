#!/usr/bin/env bash
# Sets up a self-hosted Zeron sync server on this Linux machine, reachable on
# its Tailscale/Headscale address only. Safe to rerun: it keeps the token and
# the synced data, and repairs the services.
#
#   curl -fsSL https://raw.githubusercontent.com/MaelTtt/zeron/main/selfhost/install.sh | bash
#
# ZERON_EDGE_IP / ZERON_EDGE_PORT choose another address to listen on.
set -euo pipefail

say() { printf 'zeron-selfhost: %s\n' "$*"; }
die() { say "$*" >&2; exit 1; }

main() {
  [ "$(uname -s)" = Linux ] || die "Linux only"
  for tool in node npm git curl openssl flock systemctl; do
    command -v "$tool" >/dev/null 2>&1 || die "install $tool first"
  done
  [ "$(node -p 'Number(process.versions.node.split(".")[0]) >= 22')" = true ] || die "Node 22 or newer is needed"
  systemctl --user show-environment >/dev/null 2>&1 || die "needs a systemd user session"

  home="$HOME/zeron-edge"
  data="${ZERON_DATA_DIR:-$HOME/.zeron}"
  mkdir -p "$home" "$data" "$HOME/.config/systemd/user"

  if [ ! -f "$home/edge.env" ]; then
    ip="${ZERON_EDGE_IP:-$(tailscale ip -4 2>/dev/null | head -n 1 || true)}"
    [ -n "$ip" ] || die "no Tailscale address here: join your Headscale first, or set ZERON_EDGE_IP"
    printf 'EDGE_IP=%s\nEDGE_PORT=%s\nWRANGLER_SEND_METRICS=false\n' \
      "$ip" "${ZERON_EDGE_PORT:-27640}" > "$home/edge.env"
  fi
  . "$home/edge.env"

  # A new token is a new, empty workspace: reuse the one already in use.
  if [ ! -f "$data/selfhost.json" ]; then
    token="$(sed -n 's/^ZERON_EDGE_TOKEN=//p' "$data/env" 2>/dev/null | tail -n 1 | tr -d "\"'" || true)"
    [ -n "$token" ] || token="$(id -un | tr -cd 'a-zA-Z0-9')-$(openssl rand -hex 16)@home"
    (umask 077; printf '{\n  "edge": "http://%s:%s",\n  "token": "%s"\n}\n' \
      "$EDGE_IP" "$EDGE_PORT" "$token" > "$data/selfhost.json")
  fi

  cat > "$HOME/.config/systemd/user/zeron-edge.service" <<'UNIT'
[Unit]
Description=Self-hosted Zeron sync server
After=network-online.target
StartLimitIntervalSec=0

[Service]
WorkingDirectory=%h/zeron-edge
EnvironmentFile=%h/zeron-edge/edge.env
ExecStart=%h/zeron-edge/current/edge/node_modules/.bin/wrangler dev -c %h/zeron-edge/current/selfhost.jsonc --ip ${EDGE_IP} --port ${EDGE_PORT} --local --persist-to %h/zeron-edge/data --show-interactive-dev-session=false
Restart=always
RestartSec=10

[Install]
WantedBy=default.target
UNIT
  cat > "$HOME/.config/systemd/user/zeron-edge-update.service" <<'UNIT'
[Unit]
Description=Move the self-hosted Zeron server to the current release
After=network-online.target

[Service]
Type=oneshot
ExecStart=%h/zeron-edge/update.sh --auto
TimeoutStartSec=30min
UNIT
  cat > "$HOME/.config/systemd/user/zeron-edge-update.timer" <<'UNIT'
[Unit]
Description=Check for a new release of the self-hosted Zeron server

[Timer]
OnBootSec=10min
OnUnitActiveSec=30min
RandomizedDelaySec=5min
Persistent=true

[Install]
WantedBy=timers.target
UNIT
  systemctl --user daemon-reload
  systemctl --user enable --quiet zeron-edge.service

  curl -fsSL "https://raw.githubusercontent.com/MaelTtt/zeron/main/selfhost/update.sh" -o "$home/update.sh.new"
  chmod 755 "$home/update.sh.new" && mv "$home/update.sh.new" "$home/update.sh"
  "$home/update.sh"
  systemctl --user enable --quiet --now zeron-edge-update.timer
  loginctl enable-linger "$(id -un)" 2>/dev/null \
    || say "run 'sudo loginctl enable-linger $(id -un)' so the server keeps running after you log out"

  say "ready at http://$EDGE_IP:$EDGE_PORT"
  say "on each computer: zeron link $(id -un)@$(hostname)"
}

main "$@"
