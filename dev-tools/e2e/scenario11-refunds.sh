#!/usr/bin/env bash
# Scenario 11 (T35a) EXTRA: refunds through the merchant API against the REAL application and the FAKE Payphone. Pure bash + curl
# (no node, no jq): JSON is read with bash regular expressions, enough for the flat answers of these endpoints. Prints PASS/FAIL
# like driver.mjs, never a token, key, secret or URL, and exits non-zero on the first failure.
#
# What it proves, end to end:
#  - an approved payment can be refunded by a key holding refunds:write: a partial amount is refused (409: the Payphone adapter only
#    reverses the whole payment), the full refund answers 202 (REQUESTED), the REFUND job then reaches the fake Payphone
#    (POST /api/Reverse/Client) and the refund is COMPLETED; the transaction stays APPROVED and shows refundedAmount and
#    refundableAmount; the replay of the same Idempotency-Key answers the same refund (header Idempotent-Replayed: true); another
#    key use with a different body is 422; a second refund is refused (409, nothing left); the timeline shows the refund events;
#  - a refund the provider rejects ends FAILED with the fixed code PROVIDER_REJECTED and gives its amount back (refundable again);
#  - scopes (an old key: 403 on write and read), tenant isolation (404), validation (422, 400), no internal ids or secrets;
#  - the limits report: refunded amount shown, used amount net, the monthly COUNT not given back;
#  - the webhook: the tenant's URL (https://127.0.0.1:9/...) is blocked by the SSRF guard, so the REFUND_WEBHOOK job exists, is listed
#    by the admin outbox view THROUGH its refund (right transaction and tenant) and records BLOCKED_ADDRESS. The signed delivery
#    itself is NOT observable here (nothing leaves the stack); its signature and payload are proved by the committed tests.
# NOT exercised live: a closed window (the fake does not simulate the Payphone same-day cutoff and the stack has no controllable
# clock; covered by the committed tests with a hand-driven clock), and partial refunds on a provider that allows them (only the
# test-only second provider does). The Payphone reversal itself is UNVERIFIED against the real service: this scenario proves our
# handling against the fake, which follows only the public documentation.
# If this runs after 19:55 Ecuador time the window really is closed: the scenario then checks that refusal (409) and stops there.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$FAKE_BASE/fake/links" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the fake Payphone is not answering (HTTP $HTTP_CODE at $FAKE_BASE)"

NAME="11 EXTRA refunds: merchant API, reversal through the fake Payphone, limits, scopes, isolation and the refund webhook job"
STARTED=$SECONDS
ALL_BODIES=""

fail() { echo "FAIL $NAME: $*"; exit 1; }

# ---- tiny JSON helpers over $BODY (flat strings and numbers only) ----------------------------------------------------------
jstr() { local re="\"$1\":\"([^\"]*)\""; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
jnum() { local re="\"$1\":(-?[0-9.]+)"; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
# cents <amount> : 10, 10.0, 10.00 and 7.5 as integer cents (10 -> 1000, 7.5 -> 750)
cents() { local v=$1 i f=""; i=${v%%.*}; [[ $v == *.* ]] && f=${v#*.}; f="${f}00"; printf '%s' "$((10#$i * 100 + 10#${f:0:2}))"; }
# amount_is <name> <expected cents> : the number under that JSON field of $BODY equals the expected amount
amount_is() {
  local v
  v=$(jnum "$1")
  [[ -n $v ]] || fail "$1 is missing"
  [[ $(cents "$v") == "$2" ]] || fail "$1 is '$v' (expected $(($2 / 100)).$(printf '%02d' $(($2 % 100))))"
}
count_of() { local s=$BODY needle=$1 n=0; while [[ $s == *"$needle"* ]]; do s=${s#*"$needle"}; n=$((n + 1)); done; printf '%s' "$n"; }
has() { [[ $1 == *"$2"* ]] || fail "$3"; }
lacks() { [[ $1 != *"$2"* ]] || fail "$3"; }
code() { [[ $HTTP_CODE == "$1" ]] || fail "$2 answered HTTP $HTTP_CODE (expected $1)"; }
keep() { ALL_BODIES+="$BODY"$'\n'; }

# Like lib.sh call, but also sets HEADERS (curl -i). Same arguments: METHOD PATH [JSON_BODY] [HEADER...].
call_i() {
  local method=$1 path=$2 body=${3-} h out
  shift 2
  [[ $# -gt 0 ]] && shift
  local -a args=(-sS -i --max-time 30 -X "$method" "${API_BASE}${path}" -H 'Accept: application/json')
  for h in "$@"; do args+=(-H "$h"); done
  if [[ -n $body ]]; then
    out=$(printf '%s' "$body" | curl "${args[@]}" -H 'Content-Type: application/json' --data-binary @-) || die "curl failed on $method $path"
  else
    out=$(curl "${args[@]}" </dev/null) || die "curl failed on $method $path"
  fi
  HEADERS=${out%%$'\r\n\r\n'*}
  BODY=${out#*$'\r\n\r\n'}
  [[ $HEADERS =~ ^HTTP/[0-9.]+[[:space:]]([0-9]{3}) ]] || die "no status line from $method $path"
  HTTP_CODE=${BASH_REMATCH[1]}
}

# Read the throwaway credentials without echoing them.
admin_email="" admin_password=""
while IFS='=' read -r key value; do
  case $key in
    PLATFORM_ADMIN_EMAIL) admin_email=$value ;;
    PLATFORM_ADMIN_PASSWORD) admin_password=$value ;;
  esac
done <"$ENV_FILE"
[[ -n $admin_email && -n $admin_password ]] || die "the env file lacks the platform admin values"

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
  admin POST /api/v1/tenants "{\"name\":\"E2E Refunds $1 $suffix\",\"slug\":\"e2e-refunds-$1-$suffix\",\"email\":\"refunds-$1-$suffix@e2e.test\"}"
  code 201 "create tenant $1"
  TENANT=$(jstr publicId)
}
make_key() { # make_key <tenant> <scopes-json> -> sets KEY (the secret, never printed) and KEY_PUBLIC
  admin POST "/api/v1/tenants/$1/api-keys" "{\"name\":\"e2e refunds key\",\"scopes\":$2}"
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
make_key "$TENANT_A" '["transactions:create","transactions:read","refunds:write","refunds:read"]'
KEY_A=$KEY
PUBLIC_A=$KEY_PUBLIC
# An "old" key: exactly the scopes every key had before refunds existed. It must never be able to refund or read refunds.
make_key "$TENANT_A" '["users:read","users:write","gateways:read","gateways:write","transactions:create","transactions:read","configurations:read","configurations:write","webhooks:write"]'
OLD_A=$KEY
make_key "$TENANT_B" '["transactions:read","refunds:write","refunds:read"]'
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

# ---- 3. a payment, approved through the fake Payphone ----------------------------------------------------------------------
pay_and_approve() { # pay_and_approve <externalId> <amount> -> sets TX (public id) and REF (the fake's client reference)
  local external=$1 amount=$2
  call POST /api/v1/merchant/checkout-sessions \
    "{\"externalId\":\"$external\",\"amount\":$amount,\"description\":\"E2E payment\",\"gatewayCode\":\"PAYPHONE\"}" "X-API-Key: $KEY_A"
  code 201 "create checkout session"
  local token
  token=$(jstr token)
  local -a widget=("X-Checkout-Token: $token" "X-Public-Key: $PUBLIC_A" "Origin: $DEMO_ORIGIN" "Accept: application/json")
  call POST /api/v1/checkout/session/pay "" "${widget[@]}"
  code 200 "pay"
  local url deadline
  url=$(jstr url)
  deadline=$((SECONDS + 40))
  while [[ -z $url && $SECONDS -lt $deadline ]]; do
    sleep 1.5
    call GET /api/v1/checkout/session/result "" "${widget[@]}"
    url=$(jstr url)
  done
  [[ -n $url ]] || fail "no payment link after 40 s"
  [[ $url =~ /e2e-([A-Za-z0-9_-]+)$ ]] || fail "the payment link does not look like .../e2e-<ref>"
  REF=${BASH_REMATCH[1]}
  HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 10 -X POST "$FAKE_BASE/fake/approve/$REF" || echo 000)
  code 200 "the fake approval"
  TX=""
  deadline=$((SECONDS + 60))
  while [[ -z $TX && $SECONDS -lt $deadline ]]; do
    sleep 1
    call GET "/api/v1/merchant/transactions?externalId=$external" "" "X-API-Key: $KEY_A"
    if [[ $HTTP_CODE == 200 && $BODY == *'"status":"APPROVED"'* ]]; then TX=$(jstr publicId); fi
  done
  [[ -n $TX ]] || fail "the transaction was not APPROVED after 60 s"
}

wait_refund_status() { # wait_refund_status <refund public id> <status> : up to 60 s; leaves the refund in BODY
  local deadline=$((SECONDS + 60))
  while (( SECONDS < deadline )); do
    call GET "/api/v1/merchant/refunds/$1" "" "X-API-Key: $KEY_A"
    code 200 "read the refund"
    [[ $(jstr status) == "$2" ]] && return 0
    sleep 1
  done
  fail "the refund did not reach $2 within 60 s (last status $(jstr status))"
}

pay_and_approve "e2e-refund-$suffix" "10.00"
TX1=$TX
REF1=$REF
REFUNDS="/api/v1/merchant/transactions/$TX1/refunds"

# After 19:55 Ecuador time the real window is closed: check that refusal and stop (the rest cannot work, and is not faked).
local_hm=$(TZ=America/Guayaquil date +%H%M)
if (( 10#$local_hm >= 1955 )); then
  call POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A"
  code 409 "a refund after the cutoff"
  has "$BODY" "The gateway's refund window for this transaction has closed." "the window-closed text changed"
  echo "PASS $NAME ($((SECONDS - STARTED)) s)"
  echo "     run after 19:55 Ecuador time: only the closed-window refusal (409) was checked; every other step was NOT exercised."
  exit 0
fi

# ---- 4. before any refund --------------------------------------------------------------------------------------------------
call GET "/api/v1/merchant/transactions/$TX1" "" "X-API-Key: $KEY_A"
code 200 "read the transaction"
keep
amount_is refundedAmount 0
amount_is refundableAmount 1000
has "$BODY" '"status":"APPROVED"' "the transaction is not APPROVED"

# ---- 5. scopes, isolation, validation ---------------------------------------------------------------------------------------
call POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $OLD_A"
code 403 "an old key (no refunds:write) on the refund"
call GET "$REFUNDS" "" "X-API-Key: $OLD_A"
code 403 "an old key (no refunds:read) on the list"
call GET "/api/v1/merchant/refunds/00000000-0000-4000-8000-000000000000" "" "X-API-Key: $OLD_A"
code 403 "an old key on a single refund"
call POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 401 "the refund without a key"
call POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_B"
code 404 "another tenant's key on the refund"
call GET "$REFUNDS" "" "X-API-Key: $KEY_B"
code 404 "another tenant's key on the list"
call POST "$REFUNDS" '{"amount":0,"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A"
code 422 "a zero amount"
call POST "$REFUNDS" '{"amount":1.234,"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A"
code 422 "an amount with 3 decimals"
call POST "$REFUNDS" '{"amount":1.00}' "X-API-Key: $KEY_A"
code 400 "a refund without a reason"
call POST "$REFUNDS" '{"reasonCode":"BORED"}' "X-API-Key: $KEY_A"
code 400 "an unknown reason"
call POST "$REFUNDS" '{"reasonCode":"OTHER"}' "X-API-Key: $KEY_A" "Idempotency-Key: bad key!"
code 400 "a malformed Idempotency-Key"
call POST "$REFUNDS" '{"amount":4.00,"reasonCode":"DUPLICATE"}' "X-API-Key: $KEY_A"
code 409 "a partial refund on a whole-amount-only gateway"
has "$BODY" "The gateway only refunds the whole transaction amount." "the partial-refund refusal text changed"
call GET "$REFUNDS" "" "X-API-Key: $KEY_A"
code 200 "the list after the refusals"
[[ $BODY == "[]" ]] || fail "refused requests must record nothing, the list is $BODY"

# ---- 6. the full refund: 202, replay, key reuse, completion -----------------------------------------------------------------
IDEM="e2e-refund-key-$suffix"
call_i POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A" "Idempotency-Key: $IDEM"
code 202 "the full refund"
keep
REFUND_ID=$(jstr publicId)
[[ -n $REFUND_ID ]] || fail "the refund has no publicId"
has "$BODY" '"status":"REQUESTED"' "the new refund is not REQUESTED"
has "$BODY" "\"transactionId\":\"$TX1\"" "the refund names another transaction"
has "$BODY" '"failureCode":null' "a new refund has a failure code"
lacks "$HEADERS" "Idempotent-Replayed" "the first response must not be a replay"
call_i POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A" "Idempotency-Key: $IDEM"
code 202 "the replay"
keep
[[ $(jstr publicId) == "$REFUND_ID" ]] || fail "the replay answered another refund"
has "$HEADERS" "Idempotent-Replayed: true" "the replay lacks Idempotent-Replayed: true"
call POST "$REFUNDS" '{"reasonCode":"FRAUD"}' "X-API-Key: $KEY_A" "Idempotency-Key: $IDEM"
code 422 "the same key with another body"
call GET "$REFUNDS" "" "X-API-Key: $KEY_A"
code 200 "the list after the replay"
[[ $(count_of '"publicId"') == 1 ]] || fail "the replay must not create a second refund"

wait_refund_status "$REFUND_ID" COMPLETED
keep
has "$BODY" '"failureCode":null' "a COMPLETED refund has a failure code"
call GET "/api/v1/merchant/transactions/$TX1" "" "X-API-Key: $KEY_A"
code 200 "read the refunded transaction"
keep
has "$BODY" '"status":"APPROVED"' "the transaction status changed"
amount_is refundedAmount 1000
amount_is refundableAmount 0
fake_view=$(curl -sS --max-time 10 "$FAKE_BASE/fake/links")
[[ $fake_view == *"\"ref\":\"$REF1\""*"\"reversed\":true"* ]] || fail "the fake Payphone did not receive the reversal"

call POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A"
code 409 "a second refund with nothing left"
has "$BODY" "The amount exceeds what can still be refunded for this transaction." "the exceeds-refundable text changed"

call GET "/api/v1/merchant/transactions/$TX1/events" "" "X-API-Key: $KEY_A"
code 200 "the timeline"
keep
has "$BODY" '"eventType":"REFUND_REQUESTED"' "the timeline lacks REFUND_REQUESTED"
has "$BODY" '"eventType":"REFUND_COMPLETED"' "the timeline lacks REFUND_COMPLETED"
call GET "/api/v1/merchant/refunds/$REFUND_ID" "" "X-API-Key: $KEY_B"
code 404 "another tenant's key on a refund it does not own"

# ---- 7. limits: the amount is given back, the count is not --------------------------------------------------------------------
call GET /api/v1/merchant/reports/limits-usage "" "X-API-Key: $KEY_A"
code 200 "limits usage"
keep
amount_is refunded 1000
# The merchant limits report lists the count block first: read the AMOUNT block for the net used amount.
full_body=$BODY
BODY=${BODY#*\"monthlyAmount\"}
amount_is used 0
BODY=$full_body
has "$BODY" '"monthlyCount":{"limit":null,"used":1' "the monthly count was given back (or the report shape changed)"

# ---- 8. a refund the provider rejects ends FAILED and gives its amount back ---------------------------------------------------
pay_and_approve "e2e-refund-fail-$suffix" "7.50"
TX2=$TX
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 10 -X POST "$FAKE_BASE/fake/cancel/$REF" || echo 000)
code 200 "the fake cancel (makes the reversal impossible)"
call POST "/api/v1/merchant/transactions/$TX2/refunds" '{"reasonCode":"OTHER"}' "X-API-Key: $KEY_A"
code 202 "the refund of the sale the provider will reject"
keep
FAILED_ID=$(jstr publicId)
wait_refund_status "$FAILED_ID" FAILED
keep
has "$BODY" '"failureCode":"PROVIDER_REJECTED"' "the failed refund has another failure code"
lacks "$BODY" "Invalid identifier" "a provider text reached the refund resource"
call GET "/api/v1/merchant/transactions/$TX2" "" "X-API-Key: $KEY_A"
code 200 "read the transaction with the failed refund"
keep
amount_is refundedAmount 0
amount_is refundableAmount 750

# ---- 9. the webhook jobs: listed through their refund, blocked by the SSRF guard -------------------------------------------------
job_of() { # job_of <type> <transaction> : sets JOB_STATUS and JOB_ERROR and leaves the list in BODY
  admin GET "/api/v1/admin/ops/outbox/jobs?type=$1&transactionPublicId=$2"
  code 200 "outbox job list ($1)"
  JOB_STATUS=$(jstr status)
  JOB_ERROR=$(jstr lastError)
}
job_of REFUND "$TX1"
[[ $JOB_STATUS == DONE ]] || fail "the REFUND job of the completed refund is $JOB_STATUS, expected DONE"
has "$BODY" "\"transactionPublicId\":\"$TX1\"" "the REFUND job is not listed under its transaction (the join through the refund is wrong)"
has "$BODY" "\"tenantPublicId\":\"$TENANT_A\"" "the REFUND job shows another tenant"
deadline=$((SECONDS + 60))
job_of REFUND_WEBHOOK "$TX1"
while [[ $JOB_ERROR != BLOCKED_ADDRESS && $SECONDS -lt $deadline ]]; do sleep 2; job_of REFUND_WEBHOOK "$TX1"; done
[[ $JOB_ERROR == BLOCKED_ADDRESS ]] || fail "the refund webhook job did not record BLOCKED_ADDRESS within 60 s (error '$JOB_ERROR', status $JOB_STATUS)"
has "$BODY" "\"tenantPublicId\":\"$TENANT_A\"" "the REFUND_WEBHOOK job shows another tenant"
job_of REFUND_WEBHOOK "$TX2"
[[ -n $(jstr publicId) ]] || fail "the failed refund has no REFUND_WEBHOOK job (refund.failed)"
admin GET /api/v1/admin/ops/outbox/summary
code 200 "outbox summary"
has "$BODY" '"type":"REFUND"' "the outbox summary lacks REFUND"
has "$BODY" '"type":"REFUND_WEBHOOK"' "the outbox summary lacks REFUND_WEBHOOK"

# ---- 10. nothing internal or secret in any answer -------------------------------------------------------------------------------
for forbidden in "requestedBy" "requested_by" "tenantId" "idempotency" "requestHash" "$KEY_A" "$OLD_A" "$KEY_B" "e2e-token" "e2e-store" \
  "127.0.0.1" "e2e-webhook" "https://" "whsec" "Invalid identifier"; do
  lacks "$ALL_BODIES" "$forbidden" "an answer leaks '$forbidden'"
done

echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     partial refused 409, full refund 202 then COMPLETED through the fake Payphone reversal, transaction still APPROVED with refunded/refundable amounts, replay with the same Idempotency-Key, key reuse 422, second refund 409, refund events in the timeline; a rejected reversal ends FAILED (PROVIDER_REJECTED) and gives the amount back; old key 403, other tenant 404, validation 422/400; limits: refunded shown, amount net, count kept; REFUND and REFUND_WEBHOOK jobs listed through their refund (webhook blocked by the SSRF guard: BLOCKED_ADDRESS). Closed window and the signed delivery are not observable here (see the committed tests)."
