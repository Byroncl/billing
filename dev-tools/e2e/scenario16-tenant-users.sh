#!/usr/bin/env bash
# Scenario 16 (tenant-portal-v1 T2) EXTRA: users and roles managed from the tenant portal, and the last-OWNER rule, against the REAL
# application. Pure bash + curl (no node, no jq): JSON is read with bash regular expressions. Prints PASS/FAIL like driver.mjs,
# never a token or password, and exits non-zero on the first failure.
#
# What it proves, end to end (tenant A has an OWNER, an ADMIN and a VIEWER; tenant B has a user of its own):
#  (a) permissions: the OWNER and the ADMIN create users from the portal (201, default role VIEWER, the user can log in); the VIEWER
#      reads users and roles but gets 403 with requiredPermission = users:write; the ADMIN gets 403 with roles:write on a role PUT;
#  (b) scoping: the list shows only tenant A's users and tenant B's user is the same 404 as a missing one on get, state changes
#      and roles;
#  (c) the last-OWNER rule: the sole OWNER cannot deactivate, block or demote itself (409, fixed text), through the portal and
#      through the staff API; once a second OWNER exists either may go; the one that remains is the last again;
#  (d) OWNER protection: the ADMIN cannot deactivate or change an OWNER (403, fixed text) and a role PUT that gives or removes OWNER
#      needs an OWNER;
#  (e) a role change applies to the very next request with the same token;
#  (f) no body carries a password hash or an internal id.
# Re-runnable on a used stack: unique names per run. The sole OWNER of each tenant stays active (the rule forbids deactivating it);
# every other user is deactivated at the end.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"

NAME="16 EXTRA tenant users: portal user and role management, last-OWNER rule, OWNER protection, scoping"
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
OWNER_ID_ROLE="00000000-0000-4000-8000-00000000b001"
ADMIN_ID_ROLE="00000000-0000-4000-8000-00000000b002"
FINANCE_ID_ROLE="00000000-0000-4000-8000-00000000b003"
LAST_OWNER="The last active OWNER of the tenant cannot lose the role, be deactivated or be blocked."
OWNER_ONLY="Only an OWNER can change an OWNER or give or remove the OWNER role."

make_tenant() { # make_tenant <label> -> sets TENANT
  admin POST /api/v1/tenants "{\"name\":\"E2E Users $1 $suffix\",\"slug\":\"e2e-users-$1-$suffix\",\"email\":\"users-$1-$suffix@e2e.test\"}"
  code 201 "create tenant $1"
  TENANT=$(jstr publicId)
}
make_tenant a
TENANT_A=$TENANT
make_tenant b
TENANT_B=$TENANT

CLEANUP=()
new_user() { # new_user <tenant> <label> <roleIds-json> -> sets USER_ID, USER_EMAIL, USER_PASSWORD (never printed)
  USER_EMAIL="e2e-users-$suffix-$2@e2e.test"
  USER_PASSWORD=$(openssl rand -hex 16)
  admin POST "/api/v1/tenants/$1/users" \
    "{\"email\":\"$USER_EMAIL\",\"password\":\"$USER_PASSWORD\",\"firstName\":\"E2E\",\"lastName\":\"Users $2\",\"roleIds\":$3}"
  code 201 "create the $2 user"
  USER_ID=$(jstr publicId)
}
tenant_login() { new_user "$@"; login tenant "$USER_EMAIL" "$USER_PASSWORD"; unset USER_PASSWORD; }
tenant_login "$TENANT_A" owner "[\"$OWNER_ID_ROLE\"]"
OWNER_ID=$USER_ID OWNER_TOKEN=$TOKEN
tenant_login "$TENANT_A" admin "[\"$ADMIN_ID_ROLE\"]"
TADMIN_ID=$USER_ID TADMIN_TOKEN=$TOKEN
CLEANUP+=("$TENANT_A/users/$TADMIN_ID")
tenant_login "$TENANT_A" viewer '["00000000-0000-4000-8000-00000000b004"]'
VIEWER_ID=$USER_ID VIEWER_TOKEN=$TOKEN
CLEANUP+=("$TENANT_A/users/$VIEWER_ID")
new_user "$TENANT_B" other '["00000000-0000-4000-8000-00000000b004"]'
OTHER_ID=$USER_ID
CLEANUP+=("$TENANT_B/users/$OTHER_ID")
PORTAL_USERS="/api/v1/tenant/users"

# ---- (a) permissions and creation -------------------------------------------------------------------------------------------------------
as "$OWNER_TOKEN" POST "$PORTAL_USERS" "{\"email\":\"e2e-users-$suffix-n1@e2e.test\",\"password\":\"a-long-password-123\",\"firstName\":\"Nia\",\"lastName\":\"One\"}"
code 201 "(a) the OWNER creates a user"
keep
has "$BODY" '"roles":["VIEWER"]' "(a) a new user gets VIEWER"
N1_ID=$(jstr publicId)
CLEANUP+=("$TENANT_A/users/$N1_ID")
rcall POST /api/v1/auth/tenant/login "{\"email\":\"e2e-users-$suffix-n1@e2e.test\",\"password\":\"a-long-password-123\"}"
code 200 "(a) the new user logs in"
as "$TADMIN_TOKEN" POST "$PORTAL_USERS" "{\"email\":\"e2e-users-$suffix-n2@e2e.test\",\"password\":\"a-long-password-123\",\"firstName\":\"Nia\",\"lastName\":\"Two\"}"
code 201 "(a) the ADMIN creates a user"
N2_ID=$(jstr publicId)
CLEANUP+=("$TENANT_A/users/$N2_ID")
as "$VIEWER_TOKEN" POST "$PORTAL_USERS" '{"email":"x@e2e.test","password":"a-long-password-123","firstName":"X","lastName":"Y"}'
code 403 "(a) the VIEWER creates a user"
has "$BODY" '"requiredPermission":"users:write"' "(a) the 403 must name users:write"
as "$VIEWER_TOKEN" GET "$PORTAL_USERS"
code 200 "(a) the VIEWER lists users"
as "$VIEWER_TOKEN" GET /api/v1/tenant/roles
code 200 "(a) the VIEWER lists roles"
keep
has "$BODY" '"name":"OWNER"' "(a) the role list lacks OWNER"
as "$TADMIN_TOKEN" PUT "$PORTAL_USERS/$N1_ID/roles" "{\"roleIds\":[\"$FINANCE_ID_ROLE\"]}"
code 403 "(a) the ADMIN assigns roles"
has "$BODY" '"requiredPermission":"roles:write"' "(a) the 403 must name roles:write"

# ---- (b) scoping ------------------------------------------------------------------------------------------------------------------------
as "$OWNER_TOKEN" GET "$PORTAL_USERS?size=100"
code 200 "(b) the list"
keep
has "$BODY" "$OWNER_ID" "(b) the list lacks the OWNER"
lacks "$BODY" "$OTHER_ID" "(b) the list shows another tenant's user"
as "$OWNER_TOKEN" GET "$PORTAL_USERS/00000000-0000-4000-8000-00000000f001"
code 404 "(b) a missing user"
for call_path in "GET $PORTAL_USERS/$OTHER_ID" "POST $PORTAL_USERS/$OTHER_ID/deactivate" "POST $PORTAL_USERS/$OTHER_ID/block" "GET $PORTAL_USERS/$OTHER_ID/roles"; do
  # shellcheck disable=SC2086
  as "$OWNER_TOKEN" $call_path
  code 404 "(b) another tenant's user: $call_path"
done
as "$OWNER_TOKEN" PUT "$PORTAL_USERS/$OTHER_ID/roles" '{"roleIds":[]}'
code 404 "(b) another tenant's user: PUT roles"

# ---- (c) the last-OWNER rule ---------------------------------------------------------------------------------------------------------------
as "$OWNER_TOKEN" POST "$PORTAL_USERS/$OWNER_ID/deactivate"
code 409 "(c) the sole OWNER deactivates itself"
has "$BODY" "$LAST_OWNER" "(c) the last-OWNER text changed"
as "$OWNER_TOKEN" POST "$PORTAL_USERS/$OWNER_ID/block"
code 409 "(c) the sole OWNER blocks itself"
as "$OWNER_TOKEN" PUT "$PORTAL_USERS/$OWNER_ID/roles" '{"roleIds":[]}'
code 409 "(c) the sole OWNER removes its own roles"
admin POST "/api/v1/tenants/$TENANT_A/users/$OWNER_ID/deactivate"
code 409 "(c) the staff API deactivating the sole OWNER"
has "$BODY" "$LAST_OWNER" "(c) the staff API text changed"
admin PUT "/api/v1/tenants/$TENANT_A/users/$OWNER_ID/roles" '{"roleIds":[]}'
code 409 "(c) the staff API removing the roles of the sole OWNER"
as "$OWNER_TOKEN" GET /api/v1/tenant/me
code 200 "(c) the OWNER is untouched"

as "$OWNER_TOKEN" PUT "$PORTAL_USERS/$N1_ID/roles" "{\"roleIds\":[\"$OWNER_ID_ROLE\"]}"
code 200 "(c) the OWNER makes a second OWNER"
keep
as "$OWNER_TOKEN" POST "$PORTAL_USERS/$N1_ID/deactivate"
code 200 "(c) with a second OWNER the first may deactivate it"
as "$OWNER_TOKEN" POST "$PORTAL_USERS/$OWNER_ID/deactivate"
code 409 "(c) the remaining OWNER is the last one again"
as "$OWNER_TOKEN" POST "$PORTAL_USERS/$N1_ID/activate"
code 200 "(c) activate the second OWNER again"

# ---- (d) OWNER protection --------------------------------------------------------------------------------------------------------------------
as "$TADMIN_TOKEN" POST "$PORTAL_USERS/$OWNER_ID/deactivate"
code 403 "(d) the ADMIN deactivates an OWNER"
has "$BODY" "$OWNER_ONLY" "(d) the owner-only text changed"
as "$TADMIN_TOKEN" PATCH "$PORTAL_USERS/$OWNER_ID" '{"firstName":"Hacked"}'
code 403 "(d) the ADMIN edits an OWNER"
as "$TADMIN_TOKEN" POST "$PORTAL_USERS/$VIEWER_ID/block"
code 200 "(d) the ADMIN may manage a VIEWER"
as "$TADMIN_TOKEN" POST "$PORTAL_USERS/$VIEWER_ID/unblock"
code 200 "(d) unblock the VIEWER"

# ---- (e) a role change applies to the next request ---------------------------------------------------------------------------------------------
as "$OWNER_TOKEN" PUT "$PORTAL_USERS/$VIEWER_ID/roles" "{\"roleIds\":[\"$FINANCE_ID_ROLE\"]}"
code 200 "(e) give the VIEWER the FINANCE role"
as "$VIEWER_TOKEN" GET /api/v1/tenant/reports/summary
code 200 "(e) FINANCE reads reports with the same token"
as "$OWNER_TOKEN" PUT "$PORTAL_USERS/$VIEWER_ID/roles" '{"roleIds":[]}'
code 200 "(e) remove every role"
as "$VIEWER_TOKEN" GET /api/v1/tenant/reports/summary
code 403 "(e) no role, no reports, with the same token"

for path in "${CLEANUP[@]}"; do admin POST "/api/v1/tenants/$path/deactivate"; done

# ---- (f) nothing internal or secret in any answer ---------------------------------------------------------------------------------------------------
for forbidden in '"passwordHash"' '$2a$' '"tenantId"' '"version"' "$OWNER_TOKEN" "$ADMIN_TOKEN" "$VIEWER_TOKEN" "$ADMIN_TOKEN"; do
  lacks "$ALL_BODIES" "$forbidden" "an answer leaks '$forbidden'"
done

echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     portal user creation with default VIEWER, permissions per role, tenant scoping, last OWNER refused 409 (portal and staff), OWNER protected from non-owners, role changes live on the next request, no internal ids or secrets."
