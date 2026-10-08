#!/usr/bin/env bash
# Scenario 10 (T38b) EXTRA: the support tools against the REAL application. Pure bash + curl (no node, no jq): JSON is read with
# bash regular expressions, which is enough for the flat answers of these endpoints. Prints PASS/FAIL like driver.mjs, never a
# token, key, secret or URL, and exits non-zero on the first failure.
#
# What it proves, end to end:
#  - a paid transaction gets its WEBHOOK job; the tenant's URL is blocked by the SSRF guard (https://127.0.0.1:9/...), so the
#    delivery log records BLOCKED_ADDRESS attempts; the merchant and admin views show them (fixed fields only, no URL);
#  - redelivery refusals (job still PENDING -> 409), the job dying (retry budget used up), merchant redelivery (scope
#    webhooks:write), admin retry, admin redelivery, the SAME event id on every attempt, the limit of 5 redeliveries per day (409);
#  - tenant isolation (404), scope checks (403), the platform token (401 without), the audit trail (staff actions only).
# The ONE database write is a test aid: it moves the job to its last attempt (attempts = max_attempts - 1, due now) so the worker
# itself ends it DEAD in seconds instead of after ~32 hours of real backoff. Everything else goes through the HTTP API.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$FAKE_BASE/fake/links" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the fake Payphone is not answering (HTTP $HTTP_CODE at $FAKE_BASE)"

NAME="10 EXTRA support tools: webhook delivery log, views, redelivery, limit and audit trail"
STARTED=$SECONDS
FROM=$(date -u +%Y-%m-%dT%H:%M:%SZ)

fail() { echo "FAIL $NAME: $*"; exit 1; }

# ---- tiny JSON helpers over $BODY (flat strings and numbers only) ----------------------------------------------------------
jstr() { local re="\"$1\":\"([^\"]*)\""; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
count_of() { local s=$BODY needle=$1 n=0; while [[ $s == *"$needle"* ]]; do s=${s#*"$needle"}; n=$((n + 1)); done; printf '%s' "$n"; }
values_of() {
  local s=$BODY re="\"$1\":\"([^\"]*)\"" m
  while [[ $s =~ $re ]]; do m=${BASH_REMATCH[0]}; printf '%s\n' "${BASH_REMATCH[1]}"; s=${s#*"$m"}; done
}
has() { [[ $1 == *"$2"* ]] || fail "$3"; }
lacks() { [[ $1 != *"$2"* ]] || fail "$3"; }
code() { [[ $HTTP_CODE == "$1" ]] || fail "$2 answered HTTP $HTTP_CODE (expected $1)"; }

# Read the throwaway credentials without echoing them.
admin_email="" admin_password="" db_user="kodicia_e2e" db_name="kodicia_e2e"
while IFS='=' read -r key value; do
  case $key in
    PLATFORM_ADMIN_EMAIL) admin_email=$value ;;
    PLATFORM_ADMIN_PASSWORD) admin_password=$value ;;
    DB_USERNAME) db_user=$value ;;
    DB_NAME) db_name=$value ;;
  esac
done <"$ENV_FILE"
[[ -n $admin_email && -n $admin_password ]] || die "the env file lacks the platform admin values"

db_sql() { dc exec -T db psql -U "$db_user" -d "$db_name" -tA -c "$1"; }

# ---- 1. platform login (the per-IP login limiter may be empty right after scenario 8: wait once and retry) --------------------
login() {
  call POST /api/v1/auth/platform/login "{\"email\":\"$admin_email\",\"password\":\"$admin_password\"}"
}
login
if [[ $HTTP_CODE == 429 ]]; then
  sleep 65
  login
fi
code 200 "platform login"
AUTH="Authorization: Bearer $(jstr accessToken)"
unset admin_password
admin() { call "$1" "$2" "${3-}" "$AUTH"; }

# ---- 2. two tenants and their keys ------------------------------------------------------------------------------------------
suffix=$(openssl rand -hex 3)
make_tenant() { # make_tenant <label> -> sets TENANT
  admin POST /api/v1/tenants "{\"name\":\"E2E Support $1 $suffix\",\"slug\":\"e2e-support-$1-$suffix\",\"email\":\"support-$1-$suffix@e2e.test\"}"
  code 201 "create tenant $1"
  TENANT=$(jstr publicId)
}
make_key() { # make_key <tenant> <scopes-json> -> sets KEY (the secret, never printed)
  admin POST "/api/v1/tenants/$1/api-keys" "{\"name\":\"e2e support key\",\"scopes\":$2}"
  code 201 "create API key"
  KEY=$(jstr secret)
  KEY_PUBLIC=$(jstr publicKey)
}
make_tenant a
TENANT_A=$TENANT
make_tenant b
TENANT_B=$TENANT
admin PUT "/api/v1/tenants/$TENANT_A/settings" "{\"webhookUrl\":\"https://127.0.0.1:9/e2e-webhook\",\"allowedOrigins\":[\"$DEMO_ORIGIN\"]}"
code 200 "tenant settings"
admin POST "/api/v1/tenants/$TENANT_A/settings/webhook-secret" ""
code 200 "webhook secret"
make_key "$TENANT_A" '["transactions:create","transactions:read","webhooks:write"]'
KEY_A=$KEY
PUBLIC_A=$KEY_PUBLIC
make_key "$TENANT_A" '["transactions:read"]'
READER_A=$KEY
make_key "$TENANT_B" '["transactions:read","webhooks:write"]'
KEY_B=$KEY
admin GET "/api/v1/gateways?code=PAYPHONE"
code 200 "list gateways"
GATEWAY=$(jstr publicId)
if [[ -z $GATEWAY ]]; then
  admin POST /api/v1/gateways '{"code":"PAYPHONE","name":"Payphone (e2e)"}'
  code 201 "create gateway"
  GATEWAY=$(jstr publicId)
fi
admin POST "/api/v1/tenants/$TENANT_A/gateways" "{\"gatewayPublicId\":\"$GATEWAY\",\"credentials\":{\"token\":\"e2e-token\",\"storeId\":\"e2e-store\"}}"
code 201 "enable gateway"

# ---- 3. one payment, approved through the fake Payphone ---------------------------------------------------------------------
external="e2e-support-$suffix"
call POST /api/v1/merchant/checkout-sessions \
  "{\"externalId\":\"$external\",\"amount\":1.00,\"description\":\"E2E payment\",\"gatewayCode\":\"PAYPHONE\"}" "X-API-Key: $KEY_A"
code 201 "create checkout session"
SESSION_TOKEN=$(jstr token)
widget=("X-Checkout-Token: $SESSION_TOKEN" "X-Public-Key: $PUBLIC_A" "Origin: $DEMO_ORIGIN" "Accept: application/json")
call POST /api/v1/checkout/session/pay "" "${widget[@]}"
code 200 "pay"
url=$(jstr url)
deadline=$((SECONDS + 40))
while [[ -z $url && $SECONDS -lt $deadline ]]; do
  sleep 1.5
  call GET /api/v1/checkout/session/result "" "${widget[@]}"
  url=$(jstr url)
done
[[ -n $url ]] || fail "no payment link after 40 s"
[[ $url =~ /e2e-([A-Za-z0-9_-]+)$ ]] || fail "the payment link does not look like .../e2e-<ref>"
ref=${BASH_REMATCH[1]}
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 10 -X POST "$FAKE_BASE/fake/approve/$ref" || echo 000)
code 200 "the fake approval"
TX=""
deadline=$((SECONDS + 60))
while [[ -z $TX && $SECONDS -lt $deadline ]]; do
  sleep 1
  call GET "/api/v1/merchant/transactions?externalId=$external" "" "X-API-Key: $READER_A"
  if [[ $HTTP_CODE == 200 && $BODY == *'"status":"APPROVED"'* ]]; then TX=$(jstr publicId); fi
done
[[ -n $TX ]] || fail "the transaction was not APPROVED after 60 s"

ATTEMPTS="/api/v1/admin/transactions/$TX/webhooks"
M_ATTEMPTS="/api/v1/merchant/transactions/$TX/webhooks"

# Sets ATTEMPT_COUNT (and leaves the admin view in BODY). Never call it in a command substitution: BODY must survive.
refresh_attempts() { admin GET "$ATTEMPTS"; code 200 "admin delivery view"; ATTEMPT_COUNT=$(count_of '"attemptNo":'); }
wait_attempts_above() { # wait_attempts_above <n> : the log shows more than n attempts within 40 s
  local deadline=$((SECONDS + 40))
  while (( SECONDS < deadline )); do
    refresh_attempts
    (( ATTEMPT_COUNT > $1 )) && return 0
    sleep 1
  done
  fail "no new delivery attempt within 40 s (still $1)"
}
wait_job_pending() { # the worker logs the attempt before it saves the job: wait for the job to settle
  local deadline=$((SECONDS + 20))
  while (( SECONDS < deadline )); do
    job_state
    [[ $JOB_STATUS == PENDING ]] && return 0
    sleep 1
  done
  fail "the webhook job should be PENDING, it is $JOB_STATUS"
}
job_state() { # sets JOB_ID and JOB_STATUS of the transaction's WEBHOOK job (admin outbox view)
  admin GET "/api/v1/admin/ops/outbox/jobs?type=WEBHOOK&transactionPublicId=$TX"
  code 200 "outbox job list"
  JOB_ID=$(jstr publicId)
  JOB_STATUS=$(jstr status)
}
make_dead() { # test aid: the job's LAST attempt is due now; the worker itself ends it DEAD
  local deadline=$((SECONDS + 45))
  while (( SECONDS < deadline )); do
    job_state
    [[ $JOB_STATUS == DEAD ]] && return 0
    if [[ $JOB_STATUS == PENDING ]]; then
      db_sql "UPDATE outbox_jobs SET attempts = max_attempts - 1, next_attempt_at = now() WHERE public_id = '$JOB_ID' AND status = 'PENDING'" >/dev/null
    fi
    sleep 1
  done
  fail "the webhook job did not end DEAD within 45 s (status $JOB_STATUS)"
}

# ---- 4. the delivery log records the blocked attempts; the views show only fixed fields -------------------------------------
deadline=$((SECONDS + 40))
refresh_attempts
while (( ATTEMPT_COUNT < 1 && SECONDS < deadline )); do sleep 1; refresh_attempts; done
(( ATTEMPT_COUNT >= 1 )) || fail "no delivery attempt was logged within 40 s of the approval"
admin_view=$BODY
has "$admin_view" '"outcome":"BLOCKED_ADDRESS"' "the first attempt is not BLOCKED_ADDRESS"
has "$admin_view" '"httpStatus":null' "a blocked attempt has an httpStatus"
EVENT_ID=$(jstr eventId)
[[ -n $EVENT_ID ]] || fail "the attempts carry no eventId"
for forbidden in "127.0.0.1" "e2e-webhook" "https://" "whsec" "signature" "$KEY_A"; do
  lacks "$admin_view" "$forbidden" "the admin delivery view leaks '$forbidden'"
done
call GET "$M_ATTEMPTS" "" "X-API-Key: $READER_A"
code 200 "merchant delivery view"
has "$BODY" "\"transactionId\":\"$TX\"" "the merchant view names another transaction"
has "$BODY" '"outcome":"BLOCKED_ADDRESS"' "the merchant view lacks the blocked attempt"
for forbidden in "127.0.0.1" "e2e-webhook" "https://" "whsec"; do
  lacks "$BODY" "$forbidden" "the merchant delivery view leaks '$forbidden'"
done

# ---- 5. isolation, scopes, credentials ---------------------------------------------------------------------------------------
call GET "$M_ATTEMPTS" "" "X-API-Key: $KEY_B"
code 404 "another tenant's key on the view"
call POST "$M_ATTEMPTS/redeliver" "" "X-API-Key: $KEY_B"
code 404 "another tenant's key on the redelivery"
call POST "$M_ATTEMPTS/redeliver" "" "X-API-Key: $READER_A"
code 403 "a key without webhooks:write on the redelivery"
call GET "$M_ATTEMPTS"
code 401 "the view without a key"
call GET "$ATTEMPTS"
code 401 "the admin view without a token"
call GET "$ATTEMPTS" "" "X-API-Key: $KEY_A"
code 401 "the admin view with an API key"

# ---- 6. while the delivery is still being attempted a redelivery is refused (and audited for staff) ----------------------------
IN_FLIGHT="The webhook is still being delivered. Wait until it succeeds or fails, then ask again."
wait_job_pending
call POST "$M_ATTEMPTS/redeliver" "" "X-API-Key: $KEY_A"
code 409 "a merchant redelivery while PENDING"
has "$BODY" "$IN_FLIGHT" "the in-flight refusal text changed"
admin POST "$ATTEMPTS/redeliver"
code 409 "an admin redelivery while PENDING"
has "$BODY" "$IN_FLIGHT" "the admin in-flight refusal text changed"

# ---- 7. the job dies; then merchant redelivery sends the SAME event again ----------------------------------------------------
make_dead
refresh_attempts
before=$ATTEMPT_COUNT
(( before >= 2 )) || fail "expected at least two logged attempts before the job died, found $before"
call POST "$M_ATTEMPTS/redeliver" "" "X-API-Key: $KEY_A"
code 202 "a merchant redelivery of the dead job"
has "$BODY" '"status":"QUEUED"' "the redelivery answer is not QUEUED"
has "$BODY" "\"eventId\":\"$EVENT_ID\"" "the redelivery names another event"
ACCEPTED=1
wait_attempts_above "$before"

# ---- 8. admin retry of the (now PENDING) job, then admin redelivery ---------------------------------------------------------
wait_job_pending
RETRIED_JOB=$JOB_ID
refresh_attempts
before=$ATTEMPT_COUNT
admin POST "/api/v1/admin/ops/outbox/jobs/$JOB_ID/retry"
code 200 "admin retry"
wait_attempts_above "$before"
make_dead
refresh_attempts
before=$ATTEMPT_COUNT
admin POST "$ATTEMPTS/redeliver"
code 202 "an admin redelivery"
ACCEPTED=$((ACCEPTED + 1))
wait_attempts_above "$before"

# ---- 9. up to five accepted redeliveries per transaction, the sixth is a 409 ------------------------------------------------
while (( ACCEPTED < 5 )); do
  make_dead
  refresh_attempts
  before=$ATTEMPT_COUNT
  if (( ACCEPTED % 2 == 0 )); then
    call POST "$M_ATTEMPTS/redeliver" "" "X-API-Key: $KEY_A"
  else
    admin POST "$ATTEMPTS/redeliver"
  fi
  code 202 "redelivery number $((ACCEPTED + 1))"
  ACCEPTED=$((ACCEPTED + 1))
  wait_attempts_above "$before"
done
make_dead
LIMIT="At most 5 redeliveries per transaction are allowed every 24 hours."
call POST "$M_ATTEMPTS/redeliver" "" "X-API-Key: $KEY_A"
code 409 "the sixth merchant redelivery"
has "$BODY" "$LIMIT" "the limit text changed"
admin POST "$ATTEMPTS/redeliver"
code 409 "the sixth admin redelivery"
has "$BODY" "$LIMIT" "the admin limit text changed"
job_state
[[ $JOB_STATUS == DEAD ]] || fail "refused redeliveries must leave the job DEAD, it is $JOB_STATUS"

# ---- 10. the delivery log: consecutive attempts, one event id, only blocked outcomes ------------------------------------------
admin GET "$ATTEMPTS"
code 200 "final admin delivery view"
final_view=$BODY
total=$(count_of '"attemptNo":')
mapfile -t events < <(values_of eventId)
mapfile -t outcomes < <(values_of outcome)
(( ${#events[@]} == total )) || fail "events/attempts mismatch (${#events[@]} vs $total)"
for e in "${events[@]}"; do [[ $e == "$EVENT_ID" ]] || fail "an attempt carries another event id"; done
for o in "${outcomes[@]}"; do [[ $o == BLOCKED_ADDRESS ]] || fail "an attempt outcome is $o, expected BLOCKED_ADDRESS"; done
for ((i = 1; i <= total; i++)); do has "$final_view" "\"attemptNo\":$i," "attempt number $i is missing (the count must be consecutive)"; done
(( total >= 7 )) || fail "expected at least 7 attempts after five redeliveries, found $total"

# ---- 11. the staff audit trail: admin actions only (never the merchant's redeliveries) ------------------------------------------
admin GET "/api/v1/admin/ops/audit?action=WEBHOOK_REDELIVER&occurredFrom=$FROM&size=100"
code 200 "audit (redelivery)"
audit=$BODY
rows=$(count_of "\"targetPublicId\":\"$TX\"")
ok_rows=$(count_of '"resultCode":"OK"')
# staff acted: in-flight (refused), redelivery 2 and 4 (OK), the sixth (refused: limit). Merchant redeliveries leave no row.
(( rows == 4 )) || fail "expected 4 audit rows for the transaction (1 in-flight, 2 accepted, 1 limit), found $rows"
(( ok_rows == 2 )) || fail "expected 2 accepted staff redeliveries in the audit, found $ok_rows"
has "$audit" '"resultCode":"JOB_IN_FLIGHT"' "no JOB_IN_FLIGHT audit row"
has "$audit" '"resultCode":"RATE_LIMITED"' "no RATE_LIMITED audit row"
has "$audit" '"action":"WEBHOOK_REDELIVER"' "the audit rows have another action"
admin GET "/api/v1/admin/ops/audit?action=OUTBOX_RETRY&occurredFrom=$FROM&size=100"
code 200 "audit (retry)"
has "$BODY" "\"targetPublicId\":\"$RETRIED_JOB\"" "the admin retry left no audit row"
for forbidden in "127.0.0.1" "e2e-webhook" "https://" "whsec" "$KEY_A"; do
  lacks "$audit" "$forbidden" "the audit trail leaks '$forbidden'"
done

echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     $total delivery attempts, all BLOCKED_ADDRESS, one event id; 5 redeliveries accepted (merchant and admin), the 6th refused with the fixed text; PENDING refused; isolation 404, scope 403, token 401; audit: 2 accepted + 2 refused staff redeliveries and the retry, none for merchant ones. The Kodicia-Redelivery header is not observable here: the SSRF guard blocks the request (covered by the unit and committed tests)."
