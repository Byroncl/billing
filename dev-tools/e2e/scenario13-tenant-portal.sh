#!/usr/bin/env bash
# Scenario 13 (T40c) EXTRA: the tenant portal v0 and the tenant permission enforcement against the REAL application. Pure bash +
# curl (no node, no jq): JSON is read with bash regular expressions, enough for the flat answers of these endpoints. Prints
# PASS/FAIL like driver.mjs, never a token, password or key, and exits non-zero on the first failure.
#
# What it proves, end to end (two tenants, A and B, each with its own user and one payment):
#  (a) a tenant user created through the admin API WITHOUT roleIds (so it gets the default VIEWER role) logs in with
#      POST /api/v1/auth/tenant/login and GET /api/v1/tenant/me answers 200 with its roles and its effective permissions
#      and no password hash and no internal id;
#  (b) that user reads its own transactions through the portal (list, detail, events timeline) and the summary report;
#  (c) tenant isolation both ways: B's user gets 404 (the body of a missing id) for A's transaction, detail and events, and its
#      list shows only its own payment; A's list never shows B's;
#  (d) permissions are real and read on every request: a custom TENANT role that only holds reports:read (made through the
#      admin role API and given with PUT .../roles) makes the SAME token get 403 with requiredPermission = transactions:read
#      on the transactions endpoints while reports/summary and /me stay 200; giving VIEWER back applies on the very next
#      request; a user with NO role at all still gets /me (empty roles and permissions) and 403 everywhere else;
#  (e) a platform token on /api/v1/tenant/me is 403 and a tenant token on /api/v1/tenants (and the other admin prefixes) is 403;
#      no token, a malformed token and a forged token are the same generic 401;
#  (f) deactivating the user through the admin API cuts the SAME token off at once (401) and activating it brings it back;
#  (g) no body of any answer carries an internal numeric id, a password hash or a secret.
#
# Which endpoint does the "VIEWER lacks" step use? In the portal v0 every TENANT system role (OWNER, ADMIN, FINANCE, VIEWER)
# holds transactions:read and reports:read, so no system role lacks a portal permission. The step therefore uses a CUSTOM role
# with fewer permissions (reports:read only), which is exactly how a tenant is meant to narrow a user.
#
# Re-runnable on a used stack: every tenant, user and role has a unique name per run; the users are deactivated and the custom
# role is deleted at the end. There is no failing login in this scenario, so no login lockout can be triggered. The fake Payphone
# must answer (the two payments are created through the widget flow like scenario 11; they are NOT approved, the portal shows
# them in whatever status they have).
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$FAKE_BASE/fake/links" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the fake Payphone is not answering (HTTP $HTTP_CODE at $FAKE_BASE)"

NAME="13 EXTRA tenant portal: /me, own transactions, isolation both ways, permissions on every request, platform/tenant tokens, liveness"
STARTED=$SECONDS
ALL_BODIES=""

fail() { echo "FAIL $NAME: $*"; exit 1; }

# ---- tiny JSON helpers over $BODY ---------------------------------------------------------------------------------------------
jstr() { local re="\"$1\":\"([^\"]*)\""; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
has() { [[ $1 == *"$2"* ]] || fail "$3"; }
lacks() { [[ $1 != *"$2"* ]] || fail "$3"; }
code() { [[ $HTTP_CODE == "$1" ]] || fail "$2 answered HTTP $HTTP_CODE (expected $1)"; }
keep() { ALL_BODIES+="$BODY"$'\n'; }

# Read the throwaway admin credentials without echoing them.
admin_email="" admin_password=""
while IFS='=' read -r key value; do
  case $key in
    PLATFORM_ADMIN_EMAIL) admin_email=$value ;;
    PLATFORM_ADMIN_PASSWORD) admin_password=$value ;;
  esac
done <"$ENV_FILE"
[[ -n $admin_email && -n $admin_password ]] || die "the env file lacks the platform admin values"

# ---- login with a bounded retry on 429 (the per-IP login limiter may be empty after scenario 8) -------------------------------
# login <platform|tenant> <email> <password> -> sets TOKEN. Honours Retry-After (capped at 70 s), at most 6 attempts. Never prints it.
login() {
  local kind=$1 email=$2 password=$3 attempt out headers retry body
  for attempt in 1 2 3 4 5 6; do
    body=$(printf '{"email":"%s","password":"%s"}' "$email" "$password")
    out=$(printf '%s' "$body" | curl -sS -i --max-time 30 -X POST "${API_BASE}/api/v1/auth/$kind/login" \
      -H 'Accept: application/json' -H 'Content-Type: application/json' --data-binary @- -w $'\n%{http_code}') || fail "curl failed on the login"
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

# as <token> METHOD PATH [BODY] : an authenticated call (the token never reaches the output)
as() { local token=$1; shift; call "$1" "$2" "${3-}" "Authorization: Bearer $token"; }

login platform "$admin_email" "$admin_password"
ADMIN_TOKEN=$TOKEN
unset admin_password
admin() { as "$ADMIN_TOKEN" "$@"; }

suffix=$(openssl rand -hex 3)

# ---- 1. two tenants, each with a gateway, a key, allowed origins and one tenant user -------------------------------------------
admin GET "/api/v1/gateways?code=PAYPHONE"
code 200 "list gateways"
GATEWAY=$(jstr publicId)
if [[ -z $GATEWAY ]]; then
  admin POST /api/v1/gateways '{"code":"PAYPHONE","name":"Payphone (e2e)"}'
  code 201 "create gateway"
  GATEWAY=$(jstr publicId)
fi

make_tenant() { # make_tenant <label> -> sets TENANT, KEY_SECRET, KEY_PUBLIC
  admin POST /api/v1/tenants "{\"name\":\"E2E Portal $1 $suffix\",\"slug\":\"e2e-portal-$1-$suffix\",\"email\":\"portal-$1-$suffix@e2e.test\"}"
  code 201 "create tenant $1"
  TENANT=$(jstr publicId)
  admin PUT "/api/v1/tenants/$TENANT/settings" "{\"webhookUrl\":\"https://127.0.0.1:9/e2e-webhook\",\"allowedOrigins\":[\"$DEMO_ORIGIN\"]}"
  code 200 "tenant settings $1"
  admin POST "/api/v1/tenants/$TENANT/api-keys" "{\"name\":\"e2e portal key\",\"scopes\":[\"transactions:create\",\"transactions:read\"]}"
  code 201 "create API key $1"
  KEY_SECRET=$(jstr secret)
  KEY_PUBLIC=$(jstr publicKey)
  admin POST "/api/v1/tenants/$TENANT/gateways" "{\"gatewayPublicId\":\"$GATEWAY\",\"credentials\":{\"token\":\"e2e-token\",\"storeId\":\"e2e-store\"}}"
  code 201 "enable gateway $1"
}
make_tenant a
TENANT_A=$TENANT KEY_A=$KEY_SECRET PUBLIC_A=$KEY_PUBLIC
make_tenant b
TENANT_B=$TENANT KEY_B=$KEY_SECRET PUBLIC_B=$KEY_PUBLIC

new_user() { # new_user <tenant> <label> [roleIds-json] -> sets USER_ID, USER_EMAIL, USER_PASSWORD (never printed); no roleIds = default
  local tenant=$1 label=$2 roles=${3-}
  USER_EMAIL="e2e-portal-$suffix-$label@e2e.test"
  USER_PASSWORD=$(openssl rand -hex 16)
  local extra=""
  [[ -n $roles ]] && extra=",\"roleIds\":$roles"
  admin POST "/api/v1/tenants/$tenant/users" \
    "{\"email\":\"$USER_EMAIL\",\"password\":\"$USER_PASSWORD\",\"firstName\":\"E2E\",\"lastName\":\"Portal $label\"$extra}"
  code 201 "create the $label user"
  USER_ID=$(jstr publicId)
  [[ -n $USER_ID ]] || fail "the $label user has no publicId"
}
new_user "$TENANT_A" a
has "$BODY" '"roles":["VIEWER"]' "a tenant user created without roleIds must get VIEWER"
UA_ID=$USER_ID UA_EMAIL=$USER_EMAIL UA_PASSWORD=$USER_PASSWORD
new_user "$TENANT_B" b
UB_ID=$USER_ID UB_EMAIL=$USER_EMAIL UB_PASSWORD=$USER_PASSWORD
new_user "$TENANT_A" none "[]"
has "$BODY" '"roles":[]' "roleIds [] must mean no role"
UN_ID=$USER_ID UN_EMAIL=$USER_EMAIL UN_PASSWORD=$USER_PASSWORD

login tenant "$UA_EMAIL" "$UA_PASSWORD"
TOKEN_A=$TOKEN
login tenant "$UB_EMAIL" "$UB_PASSWORD"
TOKEN_B=$TOKEN
login tenant "$UN_EMAIL" "$UN_PASSWORD"
TOKEN_N=$TOKEN
unset UA_PASSWORD UB_PASSWORD UN_PASSWORD USER_PASSWORD

# ---- 2. one payment per tenant (created through the widget flow; the portal shows them whatever their status) -------------------
make_payment() { # make_payment <key> <public key> <externalId> -> sets TX (public id)
  local key=$1 public=$2 external=$3 deadline
  call POST /api/v1/merchant/checkout-sessions \
    "{\"externalId\":\"$external\",\"amount\":2.50,\"description\":\"E2E portal payment\",\"gatewayCode\":\"PAYPHONE\"}" "X-API-Key: $key"
  code 201 "create checkout session $external"
  local token
  token=$(jstr token)
  call POST /api/v1/checkout/session/pay "" "X-Checkout-Token: $token" "X-Public-Key: $public" "Origin: $DEMO_ORIGIN" "Accept: application/json"
  code 200 "pay $external"
  TX=""
  deadline=$((SECONDS + 30))
  while [[ -z $TX && $SECONDS -lt $deadline ]]; do
    call GET "/api/v1/merchant/transactions?externalId=$external" "" "X-API-Key: $key"
    if [[ $HTTP_CODE == 200 ]]; then TX=$(jstr publicId); fi
    [[ -n $TX ]] || sleep 1
  done
  [[ -n $TX ]] || fail "the transaction $external was not created after 30 s"
}
make_payment "$KEY_A" "$PUBLIC_A" "portal-a-$suffix"
TX_A=$TX
make_payment "$KEY_B" "$PUBLIC_B" "portal-b-$suffix"
TX_B=$TX

# ---- (a) /me -----------------------------------------------------------------------------------------------------------------------
as "$TOKEN_A" GET /api/v1/tenant/me
code 200 "(a) GET /me as the VIEWER"
keep
has "$BODY" "\"publicId\":\"$UA_ID\"" "(a) /me must show the user's public id"
has "$BODY" "\"email\":\"$UA_EMAIL\"" "(a) /me must show the email"
has "$BODY" "\"tenant\":{\"publicId\":\"$TENANT_A\"" "(a) /me must show the tenant public id"
has "$BODY" "E2E Portal a $suffix" "(a) /me must show the tenant name"
has "$BODY" '"roles":["VIEWER"]' "(a) /me must list the role VIEWER"
has "$BODY" '"transactions:read"' "(a) VIEWER must hold transactions:read"
has "$BODY" '"reports:read"' "(a) VIEWER must hold reports:read"
lacks "$BODY" '"transactions:write"' "(a) VIEWER must not hold a write permission"
lacks "$BODY" '"users:write"' "(a) VIEWER must not hold users:write"
as "$TOKEN_N" GET /api/v1/tenant/me
code 200 "(a) GET /me as a user with no role"
keep
has "$BODY" '"roles":[]' "(a) a user with no role has empty roles"
has "$BODY" '"permissions":[]' "(a) a user with no role has empty permissions"

# ---- (b) own transactions ---------------------------------------------------------------------------------------------------------
as "$TOKEN_A" GET /api/v1/tenant/transactions
code 200 "(b) list own transactions"
keep
has "$BODY" "\"publicId\":\"$TX_A\"" "(b) the list must contain the tenant's own transaction"
lacks "$BODY" "$TX_B" "(c) the list of A must NOT contain B's transaction"
as "$TOKEN_A" GET "/api/v1/tenant/transactions/$TX_A"
code 200 "(b) detail of the own transaction"
keep
has "$BODY" "\"externalId\":\"portal-a-$suffix\"" "(b) the detail must show the external id"
as "$TOKEN_A" GET "/api/v1/tenant/transactions/$TX_A/events"
code 200 "(b) events of the own transaction"
keep
has "$BODY" "\"transactionId\":\"$TX_A\"" "(b) the timeline must name the transaction"
as "$TOKEN_A" GET /api/v1/tenant/reports/summary
code 200 "(b) summary"
keep
has "$BODY" '"totalCount":' "(b) the summary must have a total count"

# ---- (c) isolation both ways -------------------------------------------------------------------------------------------------------
MISSING=$(openssl rand -hex 4)-0000-4000-8000-$(openssl rand -hex 6)
as "$TOKEN_B" GET "/api/v1/tenant/transactions/$TX_A"
code 404 "(c) B reading A's transaction"
FOREIGN_BODY=${BODY//$TX_A/X}
as "$TOKEN_B" GET "/api/v1/tenant/transactions/$MISSING"
code 404 "(c) B reading a missing transaction"
MISSING_BODY=${BODY//$MISSING/X}
[[ $FOREIGN_BODY == "$MISSING_BODY" ]] || fail "(c) another tenant's transaction must answer the body of a missing one"
as "$TOKEN_B" GET "/api/v1/tenant/transactions/$TX_A/events"
code 404 "(c) B reading A's events"
as "$TOKEN_B" GET /api/v1/tenant/transactions
code 200 "(c) B's list"
keep
has "$BODY" "\"publicId\":\"$TX_B\"" "(c) B's list must contain B's own transaction"
lacks "$BODY" "$TX_A" "(c) B's list must NOT contain A's transaction"
as "$TOKEN_B" GET "/api/v1/tenant/transactions/$TX_B"
code 200 "(c) B reading its own"
as "$TOKEN_A" GET "/api/v1/tenant/transactions/$TX_B"
code 404 "(c) A reading B's transaction"
as "$TOKEN_A" GET "/api/v1/tenant/transactions?tenantPublicId=$TENANT_B"
code 200 "(c) A asking for B's tenant in the query"
lacks "$BODY" "$TX_B" "(c) a tenant id in the query must not change the scope"

# ---- (d) permissions on every request: a custom role with fewer permissions, then back to VIEWER -------------------------------------
role_id() { # role_id <scope> <name> -> prints the public id from the roles list in $BODY
  local re="\"publicId\":\"([^\"]+)\",\"scope\":\"$1\",\"tenantPublicId\":(null|\"[^\"]*\"),\"name\":\"$2\""
  [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"
  return 0
}
admin GET "/api/v1/admin/roles?scope=TENANT"
code 200 "list tenant roles"
VIEWER=$(role_id TENANT VIEWER)
[[ -n $VIEWER ]] || fail "the tenant role VIEWER is missing from GET /api/v1/admin/roles"
admin POST /api/v1/admin/roles "{\"scope\":\"TENANT\",\"tenantPublicId\":\"$TENANT_A\",\"name\":\"e2e-reports-only-$suffix\",\"description\":\"E2E reports only\",\"permissions\":[\"reports:read\"]}"
code 201 "create the reports-only role"
REPORTS_ONLY=$(jstr publicId)
[[ -n $REPORTS_ONLY ]] || fail "the new role has no publicId"
admin PUT "/api/v1/tenants/$TENANT_A/users/$UA_ID/roles" "{\"roleIds\":[\"$REPORTS_ONLY\"]}"
code 200 "(d) giving the reports-only role"
as "$TOKEN_A" GET /api/v1/tenant/transactions
code 403 "(d) transactions with the reports-only role, SAME token"
keep
has "$BODY" '"requiredPermission":"transactions:read"' "(d) the 403 must name transactions:read"
has "$BODY" 'The required permission is missing.' "(d) the 403 must have the fixed detail"
as "$TOKEN_A" GET "/api/v1/tenant/transactions/$TX_A"
code 403 "(d) detail with the reports-only role"
has "$BODY" '"requiredPermission":"transactions:read"' "(d) the detail 403 must name transactions:read"
as "$TOKEN_A" GET "/api/v1/tenant/transactions/$TX_A/events"
code 403 "(d) events with the reports-only role"
as "$TOKEN_A" GET /api/v1/tenant/reports/summary
code 200 "(d) the summary with the reports-only role"
as "$TOKEN_A" GET /api/v1/tenant/me
code 200 "(d) /me with the reports-only role"
has "$BODY" "\"roles\":[\"e2e-reports-only-$suffix\"]" "(d) /me must list the new role"
has "$BODY" '"permissions":["reports:read"]' "(d) /me must list exactly reports:read"
admin PUT "/api/v1/tenants/$TENANT_A/users/$UA_ID/roles" "{\"roleIds\":[\"$VIEWER\"]}"
code 200 "(d) giving VIEWER back"
as "$TOKEN_A" GET /api/v1/tenant/transactions
code 200 "(d) transactions again, SAME token, on the very next request"
# a user with NO role: /me yes, everything else 403 with its code
as "$TOKEN_N" GET /api/v1/tenant/transactions
code 403 "(d) transactions as a user with no role"
has "$BODY" '"requiredPermission":"transactions:read"' "(d) a user with no role must see the code it lacks"
as "$TOKEN_N" GET /api/v1/tenant/reports/summary
code 403 "(d) summary as a user with no role"
has "$BODY" '"requiredPermission":"reports:read"' "(d) the summary 403 must name reports:read"

# ---- (e) platform and tenant tokens, no token, forged tokens -----------------------------------------------------------------------
as "$ADMIN_TOKEN" GET /api/v1/tenant/me
code 403 "(e) a platform token on /api/v1/tenant/me"
has "$BODY" 'This endpoint requires a tenant access token.' "(e) the platform token 403 must say a tenant token is needed"
lacks "$BODY" 'requiredPermission' "(e) that 403 must not carry a permission code"
for path in /api/v1/tenants /api/v1/gateways /api/v1/platform-users /api/v1/admin/ops/audit; do
  as "$TOKEN_A" GET "$path"
  code 403 "(e) a tenant token on $path"
  has "$BODY" 'This endpoint requires a platform access token.' "(e) the tenant token 403 must say a platform token is needed"
done
call GET /api/v1/tenant/me
code 401 "(e) /me with no token"
NO_TOKEN_BODY=$BODY
call GET /api/v1/tenant/me "" "Authorization: Bearer x.y.z"
code 401 "(e) /me with a malformed token"
[[ $BODY == "$NO_TOKEN_BODY" ]] || fail "(e) every 401 must have the same body"
# a token with a valid shape and a wrong signature: the real header and payload of a token, a made-up signature
IFS=. read -r h p _ <<<"$TOKEN_A"
call GET /api/v1/tenant/me "" "Authorization: Bearer $h.$p.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
code 401 "(e) /me with a forged signature"
[[ $BODY == "$NO_TOKEN_BODY" ]] || fail "(e) the forged token must get the same generic 401 body"
call GET /api/v1/tenant/transactions "" "Authorization: Basic abc"
code 401 "(e) a non-Bearer scheme"

# ---- (f) liveness: the SAME token stops working the moment the user is deactivated ----------------------------------------------------
admin POST "/api/v1/tenants/$TENANT_A/users/$UA_ID/deactivate"
code 200 "(f) deactivating the user"
as "$TOKEN_A" GET /api/v1/tenant/me
code 401 "(f) /me of a deactivated user, same token"
[[ $BODY == "$NO_TOKEN_BODY" ]] || fail "(f) a deactivated user must get the same generic 401 body"
admin POST "/api/v1/tenants/$TENANT_A/users/$UA_ID/activate"
code 200 "(f) activating the user again"
as "$TOKEN_A" GET /api/v1/tenant/me
code 200 "(f) /me after the activation, same token"

# ---- (g) nothing internal in any body ----------------------------------------------------------------------------------------------------
for forbidden in 'passwordHash' '$2a$' '$2b$' '"tenantId"' '"userId"' 'e2e-token' 'e2e-store' 'credentials'; do
  lacks "$ALL_BODIES" "$forbidden" "(g) a portal answer leaks '$forbidden'"
done
re='"id":[0-9]'
[[ $ALL_BODIES =~ $re ]] && fail "(g) a portal answer carries a numeric internal id"

# ---- clean-up: nothing stays active; the custom role is deleted once nobody holds it ---------------------------------------------------
for pair in "$TENANT_A $UA_ID" "$TENANT_B $UB_ID" "$TENANT_A $UN_ID"; do
  read -r t u <<<"$pair"
  admin POST "/api/v1/tenants/$t/users/$u/deactivate"
  code 200 "deactivate a user of the scenario"
done
admin DELETE "/api/v1/admin/roles/$REPORTS_ONLY"
code 204 "delete the reports-only role"

echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     tenant login; /me with roles and permissions; own list, detail, events and summary; B gets 404 (body of a missing id) for A's transaction and the lists are disjoint; reports-only role: 403 requiredPermission on transactions with the same token, back to VIEWER on the next request; no-role user: /me 200 and 403 elsewhere; platform token on the portal 403, tenant token on the admin prefixes 403; no/forged token 401; deactivated user 401 with the same token; no internal id or hash."
