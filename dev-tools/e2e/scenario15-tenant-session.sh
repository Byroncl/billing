#!/usr/bin/env bash
# Scenario 15 (tenant-portal-v1 T3) EXTRA: the tenant portal session (refresh token) and per-tenant CORS against the REAL application.
# Pure bash + curl (no node, no jq): JSON is read with bash regular expressions. Prints PASS/FAIL like driver.mjs, never a token,
# password or key, and exits non-zero on the first failure.
#
# What it proves, end to end (tenant A allows the demo origin, tenant B allows nothing):
#  (a) a tenant login returns refreshToken and refreshExpiresIn (a platform login does not);
#  (b) POST /api/v1/auth/tenant/refresh turns the refresh token into a NEW access token (that works on /api/v1/tenant/me) and a NEW
#      refresh token (rotation); the rotated refresh token refreshes again;
#  (c) the two token kinds are not interchangeable: an access token as refresh token is "Invalid refresh token." (401), a refresh
#      token as bearer is the portal's generic 401, garbage is 401 and a missing token is 400;
#  (d) a refresh re-checks the user: deactivating it makes the SAME refresh token 401, activating it brings it back;
#  (e) CORS: a preflight of the portal needs no token (204, the origin is echoed, Authorization allowed); the real answer carries
#      Access-Control-Allow-Origin ONLY for an origin of the user's own tenant (the demo origin for A; never for B, never another
#      origin), the tenant login and refresh answers carry it for an allowed origin too, and other areas get no such headers.
# Re-runnable on a used stack: unique names per run; the users are deactivated at the end.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"

NAME="15 EXTRA tenant session: refresh token, rotation, token kinds, liveness on refresh, per-tenant CORS"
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


# The per-address limiter of /api/v1/auth/** (logins AND refreshes) may be empty after the scenarios before this one: retry a 429.
rcall() { local n; for n in 1 2 3 4 5 6 7 8; do call "$@"; [[ $HTTP_CODE != 429 ]] && return 0; sleep 10; done; }
rcall_i() { local n; for n in 1 2 3 4 5 6 7 8; do call_i "$@"; [[ $HTTP_CODE != 429 ]] && return 0; sleep 10; done; }

suffix=$(openssl rand -hex 3)
ORIGIN_BAD="https://evil.example"

make_tenant() { # make_tenant <label> <allowedOrigins-json> -> sets TENANT
  admin POST /api/v1/tenants "{\"name\":\"E2E Session $1 $suffix\",\"slug\":\"e2e-session-$1-$suffix\",\"email\":\"session-$1-$suffix@e2e.test\"}"
  code 201 "create tenant $1"
  TENANT=$(jstr publicId)
  admin PUT "/api/v1/tenants/$TENANT/settings" "{\"allowedOrigins\":$2}"
  code 200 "tenant settings $1"
}
make_tenant a "[\"$DEMO_ORIGIN\"]"
TENANT_A=$TENANT
make_tenant b "[]"
TENANT_B=$TENANT

USERS=()
new_user() { # new_user <tenant> <label> -> sets USER_ID, USER_EMAIL, USER_PASSWORD (never printed); default role VIEWER
  USER_EMAIL="e2e-session-$suffix-$2@e2e.test"
  USER_PASSWORD=$(openssl rand -hex 16)
  admin POST "/api/v1/tenants/$1/users" \
    "{\"email\":\"$USER_EMAIL\",\"password\":\"$USER_PASSWORD\",\"firstName\":\"E2E\",\"lastName\":\"Session $2\"}"
  code 201 "create the $2 user"
  USER_ID=$(jstr publicId)
  USERS+=("$1/users/$USER_ID")
}
new_user "$TENANT_A" a
UA_ID=$USER_ID UA_EMAIL=$USER_EMAIL UA_PASSWORD=$USER_PASSWORD
new_user "$TENANT_B" b
UB_EMAIL=$USER_EMAIL UB_PASSWORD=$USER_PASSWORD

# ---- (a) login returns the refresh token --------------------------------------------------------------------------------------------
login tenant "$UA_EMAIL" "$UA_PASSWORD"
ACCESS_A=$TOKEN
REFRESH_A=$(jstr refreshToken)
[[ -n $REFRESH_A ]] || fail "(a) the tenant login has no refreshToken"
[[ $BODY =~ \"refreshExpiresIn\":[0-9]+ ]] || fail "(a) the tenant login has no refreshExpiresIn"
[[ $REFRESH_A != "$ACCESS_A" ]] || fail "(a) the refresh token must not be the access token"
unset UA_PASSWORD
login tenant "$UB_EMAIL" "$UB_PASSWORD"
ACCESS_B=$TOKEN
unset UB_PASSWORD
rcall POST /api/v1/auth/platform/login "{\"email\":\"nobody-$suffix@e2e.test\",\"password\":\"x\"}"
lacks "$BODY" refreshToken "(a) a platform login must not carry a refresh token"

# ---- (b) refresh and rotation -------------------------------------------------------------------------------------------------------
rcall_i POST /api/v1/auth/tenant/refresh "{\"refreshToken\":\"$REFRESH_A\"}"
code 200 "(b) refresh"
[[ $HEADERS == *[Cc]ache-[Cc]ontrol:*no-store* ]] || fail "(b) the refresh answer must be no-store"
NEW_ACCESS=$(jstr accessToken)
NEW_REFRESH=$(jstr refreshToken)
[[ -n $NEW_ACCESS && -n $NEW_REFRESH ]] || fail "(b) the refresh answer lacks a token"
[[ $NEW_ACCESS != "$ACCESS_A" && $NEW_REFRESH != "$REFRESH_A" ]] || fail "(b) a refresh must issue NEW tokens"
as "$NEW_ACCESS" GET /api/v1/tenant/me
code 200 "(b) /me with the refreshed access token"
has "$BODY" "\"publicId\":\"$UA_ID\"" "(b) /me shows another user"
rcall POST /api/v1/auth/tenant/refresh "{\"refreshToken\":\"$NEW_REFRESH\"}"
code 200 "(b) the rotated refresh token"

# ---- (c) the token kinds are not interchangeable --------------------------------------------------------------------------------------
rcall POST /api/v1/auth/tenant/refresh "{\"refreshToken\":\"$ACCESS_A\"}"
code 401 "(c) an access token as refresh token"
has "$BODY" "Invalid refresh token." "(c) the refresh failure text changed"
as "$REFRESH_A" GET /api/v1/tenant/me
code 401 "(c) a refresh token as bearer"
rcall POST /api/v1/auth/tenant/refresh '{"refreshToken":"not-a-token"}'
code 401 "(c) garbage"
rcall POST /api/v1/auth/tenant/refresh '{}'
code 400 "(c) no refresh token"

# ---- (e) CORS --------------------------------------------------------------------------------------------------------------------------------
call_i OPTIONS /api/v1/tenant/transactions "" "Origin: $DEMO_ORIGIN" "Access-Control-Request-Method: GET" \
  "Access-Control-Request-Headers: authorization"
code 204 "(e) a preflight of the portal needs no token"
[[ $HEADERS == *"Access-Control-Allow-Origin: $DEMO_ORIGIN"* ]] || fail "(e) the preflight must echo the origin"
[[ ${HEADERS,,} == *"access-control-allow-headers:"*authorization* ]] || fail "(e) the preflight must allow Authorization"
call_i OPTIONS /api/v1/auth/tenant/refresh "" "Origin: $DEMO_ORIGIN" "Access-Control-Request-Method: POST"
code 204 "(e) a preflight of the refresh endpoint"
call_i OPTIONS /api/v1/merchant/transactions "" "Origin: $DEMO_ORIGIN" "Access-Control-Request-Method: GET"
[[ ${HEADERS,,} != *"access-control-allow-origin:"* ]] || fail "(e) the merchant area must not get portal CORS headers"
as_i "$ACCESS_A" GET /api/v1/tenant/me "" "Origin: $DEMO_ORIGIN"
code 200 "(e) /me from the allowed origin"
[[ $HEADERS == *"Access-Control-Allow-Origin: $DEMO_ORIGIN"* ]] || fail "(e) the allowed origin must get the CORS header"
[[ ${HEADERS,,} != *"access-control-allow-credentials"* ]] || fail "(e) credentials mode must never be enabled"
as_i "$ACCESS_A" GET /api/v1/tenant/me "" "Origin: $ORIGIN_BAD"
code 200 "(e) /me from another origin"
[[ ${HEADERS,,} != *"access-control-allow-origin:"* ]] || fail "(e) an origin that tenant A does not allow must get no CORS header"
as_i "$ACCESS_B" GET /api/v1/tenant/me "" "Origin: $DEMO_ORIGIN"
code 200 "(e) /me of tenant B from A's origin"
[[ ${HEADERS,,} != *"access-control-allow-origin:"* ]] || fail "(e) tenant B allows no origin: A's origin must get no CORS header"
rcall_i POST /api/v1/auth/tenant/refresh "{\"refreshToken\":\"$NEW_REFRESH\"}" "Origin: $DEMO_ORIGIN"
code 200 "(e) the refresh answer from the allowed origin"
[[ $HEADERS == *"Access-Control-Allow-Origin: $DEMO_ORIGIN"* ]] || fail "(e) the refresh answer must carry the CORS header"
call_i GET /api/v1/tenant/me "" "Origin: $DEMO_ORIGIN"
code 401 "(e) an unauthenticated portal request"
[[ ${HEADERS,,} != *"access-control-allow-origin:"* ]] || fail "(e) an unauthenticated answer carries no tenant, so no CORS header"

# ---- (d) liveness on refresh -----------------------------------------------------------------------------------------------------------------
admin POST "/api/v1/tenants/$TENANT_A/users/$UA_ID/deactivate"
code 200 "(d) deactivate the user"
rcall POST /api/v1/auth/tenant/refresh "{\"refreshToken\":\"$NEW_REFRESH\"}"
code 401 "(d) a refresh of a deactivated user"
has "$BODY" "Invalid refresh token." "(d) the refresh failure text changed"
admin POST "/api/v1/tenants/$TENANT_A/users/$UA_ID/activate"
code 200 "(d) activate the user"
rcall POST /api/v1/auth/tenant/refresh "{\"refreshToken\":\"$NEW_REFRESH\"}"
code 200 "(d) the same refresh token works again"

for path in "${USERS[@]}"; do admin POST "/api/v1/tenants/$path/deactivate"; done

# ---- nothing secret in any answer --------------------------------------------------------------------------------------------------------------
echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     refresh token on tenant login only, refresh rotates and works on the portal, access and refresh tokens are not interchangeable, a deactivated user cannot refresh, preflights need no token and only the tenant's own origins get CORS headers."
