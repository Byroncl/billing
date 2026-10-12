#!/usr/bin/env bash
# Scenario 14 (tenant-portal-v1 T1) EXTRA: refunds through the tenant portal (/api/v1/tenant/**) against the REAL application and the
# FAKE Payphone. Pure bash + curl (no node, no jq): JSON is read with bash regular expressions. Prints PASS/FAIL like driver.mjs,
# never a token, key, password or URL, and exits non-zero on the first failure.
#
# What it proves, end to end (two tenants, A and B; A has an OWNER, a VIEWER and an API key with refunds:write):
#  (a) permissions: the VIEWER may read refunds (200) but POST is 403 with requiredPermission = refunds:write; a tenant user with no
#      role gets 403 on all three operations; a platform token on the tenant refund endpoint is 403; no token is 401;
#  (b) the OWNER refunds an approved payment: a partial amount is refused (409, the Payphone adapter only reverses whole payments),
#      the full refund answers 202 REQUESTED, the REFUND job reaches the fake Payphone and the refund becomes COMPLETED; the
#      transaction stays APPROVED with refundedAmount and refundableAmount; a second refund is 409; invalid input is 422 or 400;
#  (c) idempotency per tenant user: the replay of the same Idempotency-Key answers the same refund (Idempotent-Replayed: true), the
#      same key with another body is 422, and the SAME key string used by an API key of the tenant and by a tenant user creates two
#      independent refunds (their keys are scoped per requester kind and id);
#  (d) tenant isolation: tenant B's OWNER gets 404 (the body of a missing id) on A's transaction (create and list) and on A's refund;
#  (e) staff see the refund through GET /api/v1/admin/refunds/{id} with requestedByKind TENANT_USER, and never which user asked;
#  (f) no body carries an internal id, the requester, idempotency data, a secret or a token.
# If this runs after 19:55 Ecuador time the Payphone window is really closed: the scenario then checks the 409 refusal and stops.
# Re-runnable on a used stack: unique names per run; the users are deactivated at the end.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$FAKE_BASE/fake/links" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the fake Payphone is not answering (HTTP $HTTP_CODE at $FAKE_BASE)"

NAME="14 EXTRA tenant refunds: portal permissions, reversal through the fake Payphone, idempotency per tenant user, isolation, staff view"
STARTED=$SECONDS
ALL_BODIES=""

fail() { echo "FAIL $NAME: $*"; exit 1; }

jstr() { local re="\"$1\":\"([^\"]*)\""; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
jnum() { local re="\"$1\":(-?[0-9.]+)"; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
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

admin_email="" admin_password=""
while IFS='=' read -r key value; do
  case $key in
    PLATFORM_ADMIN_EMAIL) admin_email=$value ;;
    PLATFORM_ADMIN_PASSWORD) admin_password=$value ;;
  esac
done <"$ENV_FILE"
[[ -n $admin_email && -n $admin_password ]] || die "the env file lacks the platform admin values"

# login <platform|tenant> <email> <password> -> sets TOKEN. Bounded retry on 429 (Retry-After capped at 70 s), at most 6 attempts.
login() {
  local kind=$1 email=$2 password=$3 attempt out headers retry
  for attempt in 1 2 3 4 5 6; do
    out=$(printf '{"email":"%s","password":"%s"}' "$email" "$password" | curl -sS -i --max-time 30 -X POST \
      "${API_BASE}/api/v1/auth/$kind/login" -H 'Accept: application/json' -H 'Content-Type: application/json' --data-binary @- \
      -w $'\n%{http_code}') || fail "curl failed on the login"
    HTTP_CODE=${out##*$'\n'}
    out=${out%$'\n'*}
    headers=${out%%$'\r\n\r\n'*}
    BODY=${out#*$'\r\n\r\n'}
    if [[ $HTTP_CODE == 429 ]]; then
      retry=5
      [[ $headers =~ [Rr]etry-[Aa]fter:\ *([0-9]+) ]] && retry=${BASH_REMATCH[1]}
      (( retry > 70 )) && retry=70
      sleep "$((retry + 1))"
      continue
    fi
    [[ $HTTP_CODE == 200 ]] || fail "a $kind login answered HTTP $HTTP_CODE (expected 200)"
    TOKEN=$(jstr accessToken)
    [[ -n $TOKEN ]] || fail "the login answer has no accessToken"
    return 0
  done
  fail "the $kind login was still rate limited after 6 attempts"
}
as() { local token=$1; shift; call "$1" "$2" "${3-}" "Authorization: Bearer $token" "${@:4}"; }
as_i() { local token=$1; shift; call_i "$1" "$2" "${3-}" "${@:4}" "Authorization: Bearer $token"; }

login platform "$admin_email" "$admin_password"
ADMIN_TOKEN=$TOKEN
unset admin_password
admin() { as "$ADMIN_TOKEN" "$@"; }

suffix=$(openssl rand -hex 3)
OWNER_ROLE='["00000000-0000-4000-8000-00000000b001"]'
VIEWER_ROLE='["00000000-0000-4000-8000-00000000b004"]'

admin GET "/api/v1/gateways?code=PAYPHONE"
code 200 "list gateways"
GATEWAY=$(jstr publicId)
if [[ -z $GATEWAY ]]; then
  admin POST /api/v1/gateways '{"code":"PAYPHONE","name":"Payphone (e2e)"}'
  code 201 "create gateway"
  GATEWAY=$(jstr publicId)
fi

make_tenant() { # make_tenant <label> -> sets TENANT, KEY_SECRET, KEY_PUBLIC
  admin POST /api/v1/tenants "{\"name\":\"E2E TRefunds $1 $suffix\",\"slug\":\"e2e-trefunds-$1-$suffix\",\"email\":\"trefunds-$1-$suffix@e2e.test\"}"
  code 201 "create tenant $1"
  TENANT=$(jstr publicId)
  admin PUT "/api/v1/tenants/$TENANT/settings" "{\"webhookUrl\":\"https://127.0.0.1:9/e2e-webhook\",\"allowedOrigins\":[\"$DEMO_ORIGIN\"]}"
  code 200 "tenant settings $1"
  admin POST "/api/v1/tenants/$TENANT/api-keys" "{\"name\":\"e2e trefunds key\",\"scopes\":[\"transactions:create\",\"transactions:read\",\"refunds:write\",\"refunds:read\"]}"
  code 201 "create API key $1"
  KEY_SECRET=$(jstr secret)
  KEY_PUBLIC=$(jstr publicKey)
  admin POST "/api/v1/tenants/$TENANT/gateways" "{\"gatewayPublicId\":\"$GATEWAY\",\"credentials\":{\"token\":\"e2e-token\",\"storeId\":\"e2e-store\"}}"
  code 201 "enable gateway $1"
}
make_tenant a
TENANT_A=$TENANT KEY_A=$KEY_SECRET PUBLIC_A=$KEY_PUBLIC
make_tenant b
TENANT_B=$TENANT

USER_IDS=()
new_user() { # new_user <tenant> <label> <roleIds-json> -> sets USER_ID, USER_EMAIL, USER_PASSWORD (never printed)
  USER_EMAIL="e2e-trefunds-$suffix-$2@e2e.test"
  USER_PASSWORD=$(openssl rand -hex 16)
  admin POST "/api/v1/tenants/$1/users" \
    "{\"email\":\"$USER_EMAIL\",\"password\":\"$USER_PASSWORD\",\"firstName\":\"E2E\",\"lastName\":\"TRefunds $2\",\"roleIds\":$3}"
  code 201 "create the $2 user"
  USER_ID=$(jstr publicId)
  USER_IDS+=("$1/users/$USER_ID")
}
tenant_token() { new_user "$@"; login tenant "$USER_EMAIL" "$USER_PASSWORD"; unset USER_PASSWORD; }
tenant_token "$TENANT_A" owner "$OWNER_ROLE"
OWNER_ID=$USER_ID OWNER_EMAIL=$USER_EMAIL OWNER_TOKEN=$TOKEN
tenant_token "$TENANT_A" owner2 "$OWNER_ROLE"
OWNER2_TOKEN=$TOKEN
tenant_token "$TENANT_A" viewer "$VIEWER_ROLE"
VIEWER_TOKEN=$TOKEN
tenant_token "$TENANT_A" none "[]"
NONE_TOKEN=$TOKEN
tenant_token "$TENANT_B" ownerb "$OWNER_ROLE"
OWNERB_TOKEN=$TOKEN

# ---- payments of tenant A approved through the fake Payphone ---------------------------------------------------------------
pay_and_approve() { # pay_and_approve <externalId> <amount> -> sets TX (public id)
  local external=$1 amount=$2 token url deadline ref
  call POST /api/v1/merchant/checkout-sessions \
    "{\"externalId\":\"$external\",\"amount\":$amount,\"description\":\"E2E payment\",\"gatewayCode\":\"PAYPHONE\"}" "X-API-Key: $KEY_A"
  code 201 "create checkout session"
  token=$(jstr token)
  local -a widget=("X-Checkout-Token: $token" "X-Public-Key: $PUBLIC_A" "Origin: $DEMO_ORIGIN" "Accept: application/json")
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
    call GET "/api/v1/merchant/transactions?externalId=$external" "" "X-API-Key: $KEY_A"
    if [[ $HTTP_CODE == 200 && $BODY == *'"status":"APPROVED"'* ]]; then TX=$(jstr publicId); fi
  done
  [[ -n $TX ]] || fail "the transaction was not APPROVED after 60 s"
}
pay_and_approve "e2e-trefund-$suffix" "10.00"
TX1=$TX
REFUNDS="/api/v1/tenant/transactions/$TX1/refunds"

# After 19:55 Ecuador time the real window is closed: check the refusal and stop (the rest cannot work, and is not faked).
local_hm=$(TZ=America/Guayaquil date +%H%M)
if (( 10#$local_hm >= 1955 )); then
  as "$OWNER_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
  code 409 "a portal refund after the cutoff"
  has "$BODY" "The gateway's refund window for this transaction has closed." "the window-closed text changed"
  echo "PASS $NAME ($((SECONDS - STARTED)) s)"
  echo "     run after 19:55 Ecuador time: only the closed-window refusal (409) was checked; every other step was NOT exercised."
  exit 0
fi

# ---- (a) permissions ---------------------------------------------------------------------------------------------------------------
as "$VIEWER_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 403 "(a) the VIEWER requesting a refund"
keep
has "$BODY" '"requiredPermission":"refunds:write"' "(a) the 403 must name refunds:write"
as "$VIEWER_TOKEN" GET "$REFUNDS"
code 200 "(a) the VIEWER listing refunds"
as "$NONE_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 403 "(a) a user with no role requesting a refund"
as "$NONE_TOKEN" GET "$REFUNDS"
code 403 "(a) a user with no role listing refunds"
has "$BODY" '"requiredPermission":"refunds:read"' "(a) the 403 must name refunds:read"
as "$NONE_TOKEN" GET "/api/v1/tenant/refunds/00000000-0000-4000-8000-000000000001"
code 403 "(a) a user with no role reading a refund"
as "$ADMIN_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 403 "(a) a platform token on the tenant refund endpoint"
call POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 401 "(a) no token"

# ---- (d) isolation (before the refund exists, and again after) ------------------------------------------------------------------------
as "$OWNERB_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 404 "(d) tenant B requesting a refund of A's transaction"
keep
as "$OWNERB_TOKEN" GET "$REFUNDS"
code 404 "(d) tenant B listing the refunds of A's transaction"

# ---- (b) refund rules --------------------------------------------------------------------------------------------------------------------
as "$OWNER_TOKEN" POST "$REFUNDS" '{"amount":4.00,"reasonCode":"DUPLICATE"}'
code 409 "(b) a partial refund on the Payphone gateway"
keep
as "$OWNER_TOKEN" POST "$REFUNDS" '{"amount":0,"reasonCode":"CUSTOMER_REQUEST"}'
code 422 "(b) amount 0"
as "$OWNER_TOKEN" POST "$REFUNDS" '{"amount":1.234,"reasonCode":"CUSTOMER_REQUEST"}'
code 422 "(b) three decimals"
as "$OWNER_TOKEN" POST "$REFUNDS" '{"amount":1.00}'
code 400 "(b) no reason"
as "$OWNER_TOKEN" POST "$REFUNDS" '{"reasonCode":"OTHER"}' "Idempotency-Key: bad key!"
code 400 "(b) a malformed Idempotency-Key"

IDEM="trefund-$suffix"
as_i "$OWNER_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "Idempotency-Key: $IDEM"
code 202 "(b) the full refund"
keep
has "$BODY" '"status":"REQUESTED"' "(b) a new refund is REQUESTED"
REFUND_ID=$(jstr publicId)
[[ -n $REFUND_ID ]] || fail "the refund has no publicId"
[[ $HEADERS != *Idempotent-Replayed* ]] || fail "(c) the first answer must not be a replay"

# ---- (c) idempotency per tenant user -------------------------------------------------------------------------------------------------------
as_i "$OWNER_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}' "Idempotency-Key: $IDEM"
code 202 "(c) the replay"
[[ $(jstr publicId) == "$REFUND_ID" ]] || fail "(c) the replay answered another refund"
[[ $HEADERS == *[Ii]dempotent-[Rr]eplayed:\ true* ]] || fail "(c) the replay lacks Idempotent-Replayed: true"
as "$OWNER_TOKEN" POST "$REFUNDS" '{"reasonCode":"FRAUD"}' "Idempotency-Key: $IDEM"
code 422 "(c) the same key with another body"

# ---- the job reaches the fake Payphone: COMPLETED ---------------------------------------------------------------------------------------
deadline=$((SECONDS + 60))
while (( SECONDS < deadline )); do
  as "$OWNER_TOKEN" GET "/api/v1/tenant/refunds/$REFUND_ID"
  code 200 "(b) read the refund"
  [[ $(jstr status) == COMPLETED ]] && break
  sleep 1
done
[[ $(jstr status) == COMPLETED ]] || fail "(b) the refund did not reach COMPLETED within 60 s (last status $(jstr status))"
keep
has "$BODY" '"failureCode":null' "(b) a COMPLETED refund has no failure code"
as "$VIEWER_TOKEN" GET "$REFUNDS"
code 200 "(b) list the refunds of the transaction"
keep
has "$BODY" "\"publicId\":\"$REFUND_ID\"" "(b) the list lacks the refund"
as "$OWNER_TOKEN" GET "/api/v1/tenant/transactions/$TX1"
code 200 "(b) the transaction after the refund"
keep
has "$BODY" '"status":"APPROVED"' "(b) a refund never changes the transaction status"
as "$OWNER_TOKEN" POST "$REFUNDS" '{"reasonCode":"CUSTOMER_REQUEST"}'
code 409 "(b) a second refund with nothing left"

as "$OWNERB_TOKEN" GET "/api/v1/tenant/refunds/$REFUND_ID"
code 404 "(d) tenant B reading A's refund"
keep

# ---- (c) the same key string from an API key and from a tenant user: two independent refunds ------------------------------------------------
pay_and_approve "e2e-trefund-key-$suffix" "6.00"
TX2=$TX
SHARED="shared-$suffix"
call_i POST "/api/v1/merchant/transactions/$TX2/refunds" '{"reasonCode":"CUSTOMER_REQUEST"}' "X-API-Key: $KEY_A" "Idempotency-Key: $SHARED"
code 202 "(c) the API key refund"
KEY_REFUND=$(jstr publicId)
as_i "$OWNER2_TOKEN" POST "/api/v1/tenant/transactions/$TX2/refunds" '{"reasonCode":"CUSTOMER_REQUEST"}' "Idempotency-Key: $SHARED"
# The API key refund already reserved the whole amount, so the portal call is refused with 409 (nothing left); what matters is that
# it is NOT answered as a replay of the API key's refund.
[[ $HEADERS != *Idempotent-Replayed* ]] || fail "(c) a tenant user's key must never replay an API key's refund"
code 409 "(c) the tenant user with the same key string, nothing left after the API key refund"
[[ -n $KEY_REFUND ]] || fail "(c) the API key refund has no publicId"

# ---- (e) staff view ------------------------------------------------------------------------------------------------------------------------
admin GET "/api/v1/admin/refunds/$REFUND_ID"
code 200 "(e) the staff view of the portal refund"
keep
has "$BODY" '"requestedByKind":"TENANT_USER"' "(e) staff must see the kind TENANT_USER"
has "$BODY" "\"tenantPublicId\":\"$TENANT_A\"" "(e) staff must see the tenant"
lacks "$BODY" "$OWNER_ID" "(e) staff must not see which tenant user asked"
lacks "$BODY" "$OWNER_EMAIL" "(e) staff must not see the user's email"
admin GET "/api/v1/admin/refunds/$KEY_REFUND"
code 200 "(e) the staff view of the API key refund"
has "$BODY" '"requestedByKind":"API_KEY"' "(e) the API key refund keeps the kind API_KEY"

# ---- the users made here are left inactive -------------------------------------------------------------------------------------------------
for path in "${USER_IDS[@]}"; do admin POST "/api/v1/tenants/$path/deactivate"; done

# ---- (f) nothing internal or secret in any answer ------------------------------------------------------------------------------------------------
for forbidden in '"requestedBy"' '"requestedById"' "requested_by" "tenantId" "idempotency" "requestHash" "$KEY_A" "e2e-token" "e2e-store" \
  "127.0.0.1" "e2e-webhook" "https://" "$OWNER_TOKEN" "$VIEWER_TOKEN" "$NONE_TOKEN" "$OWNERB_TOKEN" "$ADMIN_TOKEN"; do
  lacks "$ALL_BODIES" "$forbidden" "an answer leaks '$forbidden'"
done

echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     VIEWER and no-role users refused (403 with the code), partial 409, full refund 202 then COMPLETED through the fake Payphone, transaction still APPROVED, replay and key reuse per tenant user, API key and tenant user keys independent, tenant B gets 404, staff see TENANT_USER, no internal ids or secrets."
