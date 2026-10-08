#!/usr/bin/env bash
# Serves the widget demo page with the JDK's jwebserver (127.0.0.1:8099, PID in dev-tools/e2e/.demo.pid) and creates ONE
# fresh checkout session through the merchant API. Prints only what the demo page asks for: api-base, public key and the
# one-time session token (a throwaway value; paste it into the page), plus the demo URL.
# Environment: WIDGET_DIR (default: ../kodicia-widget next to this repository), DEMO_AMOUNT (default 1.00).
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $SESSION_FILE ]] || die "$SESSION_FILE not found: run up.sh and seed.sh (or seed-real.sh) first"
WIDGET_DIR="${WIDGET_DIR:-$(cd "$ROOT/.." && pwd)/kodicia-widget}"
[[ -f $WIDGET_DIR/demo/index.html ]] || die "the widget project was not found at $WIDGET_DIR (set WIDGET_DIR)"
JWEBSERVER="${JAVA_HOME:-$(echo ~/.local/jdk/jdk-21*)}/bin/jwebserver"
[[ -x $JWEBSERVER ]] || die "jwebserver was not found at $JWEBSERVER (set JAVA_HOME to a JDK 18+)"

running=0
if [[ -f $DEMO_PID_FILE ]]; then
  pid=$(<"$DEMO_PID_FILE")
  if [[ $pid =~ ^[0-9]+$ && -r /proc/$pid/cmdline ]]; then running=1; echo "The demo server is already running (PID file $DEMO_PID_FILE)."; fi
fi
if [[ $running == 0 ]]; then
  port_busy $DEMO_PORT && die "port $DEMO_PORT is busy: free it first"
  ( "$JWEBSERVER" -b 127.0.0.1 -p $DEMO_PORT -d "$WIDGET_DIR" >/dev/null 2>&1 & echo $! >"$DEMO_PID_FILE" )
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    [[ $(curl -sS -o /dev/null -w '%{http_code}' --max-time 2 "http://127.0.0.1:$DEMO_PORT/demo/index.html" 2>/dev/null || true) == 200 ]] && break
    sleep 1
  done
fi

API_BASE=$(node "$JSONX" get apiBase "$SESSION_FILE") || die "the session file has no apiBase"
secret=$(node "$JSONX" get secretKey "$SESSION_FILE") || die "the session file has no secretKey"
public_key=$(node "$JSONX" get publicKey "$SESSION_FILE") || die "the session file has no publicKey"
create_session "$secret" "demo-$(openssl rand -hex 4)" "${DEMO_AMOUNT:-1.00}"
unset secret

echo
echo "Demo page : http://localhost:$DEMO_PORT/demo/index.html"
echo "api-base  : $API_BASE"
echo "public key: $public_key"
echo "token     : $SESSION_TOKEN   (one-time, expires in 15 minutes; run demo.sh again for another)"
echo
echo "Stop the demo server with dev-tools/e2e/down.sh."
