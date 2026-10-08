#!/usr/bin/env bash
# Shared helpers for the dev-only e2e scripts. Sourced, never executed. No function here prints a secret.

E2E_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$E2E_DIR/../.." && pwd)"
# The E2E_* overrides exist only so a scenario script can be pointed at another throwaway stack (own project name, compose file,
# env file and ports); the defaults are the real harness.
E2E_PROJECT="${E2E_PROJECT:-kodicia-e2e}"
COMPOSE_FILE="${E2E_COMPOSE_FILE:-$ROOT/docker-compose.e2e.yml}"
ENV_FILE="${E2E_ENV_FILE:-$E2E_DIR/.env.e2e}"
SESSION_FILE="$E2E_DIR/.session.json"
DEMO_PID_FILE="$E2E_DIR/.demo.pid"
JSONX="$E2E_DIR/jsonx.mjs"

APP_PORT="${E2E_APP_PORT:-8082}"
DB_PORT=5434
FAKE_PORT="${E2E_FAKE_PORT:-8090}"
DEMO_PORT=8099
API_BASE="${API_BASE:-http://127.0.0.1:$APP_PORT}"
FAKE_BASE="http://127.0.0.1:$FAKE_PORT"
DEMO_ORIGIN="http://localhost:$DEMO_PORT"

die() { echo "ERROR: $*" >&2; exit 1; }

# The ONLY way this project calls docker compose: own project name, explicit env file (so the repository's .env is never read).
dc() {
  docker compose -p "$E2E_PROJECT" -f "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"
}

# port_busy <port> : true when something listens on it (bash only, parses `ss -ltn`)
port_busy() {
  local line
  while read -r line; do
    [[ $line =~ [:.]$1[[:space:]] ]] && return 0
  done < <(ss -ltn)
  return 1
}

# jget <dotted.path> : value from the JSON in $BODY (empty output and exit 1 when absent)
jget() { printf '%s' "$BODY" | node "$JSONX" get "$1"; }

# call METHOD PATH [JSON_BODY] [HEADER...]  -> sets HTTP_CODE and BODY (curl to the configured API_BASE only)
call() {
  local method=$1 path=$2 body=${3-}
  shift 2
  [[ $# -gt 0 ]] && shift
  local -a args=(-sS --max-time 30 -X "$method" "${API_BASE}${path}" -H 'Accept: application/json' -w $'\n%{http_code}')
  local h
  for h in "$@"; do args+=(-H "$h"); done
  local out
  if [[ -n $body ]]; then
    out=$(printf '%s' "$body" | curl "${args[@]}" -H 'Content-Type: application/json' --data-binary @-) || die "curl failed on $method $path"
  else
    out=$(curl "${args[@]}" </dev/null) || die "curl failed on $method $path"
  fi
  HTTP_CODE=${out##*$'\n'}
  BODY=${out%$'\n'*}
}

# expect_code <what> <code...> : dies (without the body, which may hold secrets) unless HTTP_CODE is one of the codes
expect_code() {
  local what=$1 c
  shift
  for c in "$@"; do [[ $HTTP_CODE == "$c" ]] && return 0; done
  die "$what answered HTTP $HTTP_CODE (expected $*)"
}

# create_session <secret-key> <externalId> [amount] : creates a checkout session and sets SESSION_TOKEN (one-time)
create_session() {
  local secret=$1 external=$2 amount=${3:-1.00}
  call POST /api/v1/merchant/checkout-sessions \
    "{\"externalId\":\"$external\",\"amount\":$amount,\"description\":\"E2E payment\",\"gatewayCode\":\"PAYPHONE\"}" \
    "X-API-Key: $secret"
  expect_code "create checkout session" 201
  SESSION_TOKEN=$(jget token) || die "the session response has no token"
}
