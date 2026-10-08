#!/usr/bin/env bash
# Scenario 12 (T40b2) EXTRA: roles and permissions against the REAL application. Pure bash + curl (no node, no jq): JSON is
# read with bash regular expressions, enough for the flat answers of these endpoints. Prints PASS/FAIL like driver.mjs, never a
# token, password or key, and exits non-zero on the first failure. (Scenario 11 is reserved for another line of work.)
#
# What it proves, end to end:
#  (a) a SUPPORT platform user, created through the admin API with `roleIds`, logs in, gets 200 on an ops:read endpoint and 403
#      with `requiredPermission` = tenants:write on a tenants write endpoint;
#  (b) a role change takes effect on the NEXT request with the SAME token: READ_ONLY keeps the ops read and still cannot write,
#      FINANCE has no ops:read any more (403 with its code) but reads transactions;
#  (c) the last active SUPER_ADMIN cannot be demoted, deactivated or blocked (409), neither by an operator nor by itself, while
#      with a second SUPER_ADMIN the demotion of one succeeds, a SUPER_ADMIN may deactivate itself, and the new last one is
#      protected again;
#  (d) the role APIs refuse wrong-scope grants (422): a TENANT role with a PLATFORM permission, a PLATFORM role with a TENANT-only
#      permission, a TENANT role given to a platform user; and the single DELETE of the API removes an unassigned custom role.
#
# Safety. The harness admin is the one active SUPER_ADMIN of the stack, so the refusals of (c) are aimed at it. They are sent by
# a dedicated OPERATOR user (custom role with platform-users:read/write, NOT a SUPER_ADMIN): if a build ever answered 200 instead
# of 409, the operator restores the admin at once (role, unblock, activate) and the scenario fails. There is no failing login in
# this scenario, so no login lockout can touch the admin. Re-runnable on a used stack: every user and role has a unique name per
# run, leftovers of a failed run (active users named e2e-roles-*) are deactivated first, and the scenario deactivates what it
# created at the end (inactive users never count as SUPER_ADMIN holders).
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"

NAME="12 EXTRA roles and permissions: SUPPORT user, role change with the same token, last SUPER_ADMIN, wrong-scope grants"
STARTED=$SECONDS
FROM=$(date -u +%Y-%m-%dT%H:%M:%SZ)

fail() { echo "FAIL $NAME: $*"; exit 1; }

# ---- tiny JSON helpers over $BODY ---------------------------------------------------------------------------------------------
jstr() { local re="\"$1\":\"([^\"]*)\""; [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"; return 0; }
count_of() { local s=$BODY needle=$1 n=0; while [[ $s == *"$needle"* ]]; do s=${s#*"$needle"}; n=$((n + 1)); done; printf '%s' "$n"; }
values_of() {
  local s=$BODY re="\"$1\":\"([^\"]*)\"" m
  while [[ $s =~ $re ]]; do m=${BASH_REMATCH[0]}; printf '%s\n' "${BASH_REMATCH[1]}"; s=${s#*"$m"}; done
}
has() { [[ $1 == *"$2"* ]] || fail "$3"; }
lacks() { [[ $1 != *"$2"* ]] || fail "$3"; }
code() { [[ $HTTP_CODE == "$1" ]] || fail "$2 answered HTTP $HTTP_CODE (expected $1)"; }

# Read the throwaway admin credentials without echoing them.
admin_email="" admin_password=""
while IFS='=' read -r key value; do
  case $key in
    PLATFORM_ADMIN_EMAIL) admin_email=$value ;;
    PLATFORM_ADMIN_PASSWORD) admin_password=$value ;;
  esac
done <"$ENV_FILE"
[[ -n $admin_email && -n $admin_password ]] || die "the env file lacks the platform admin values"

# ---- login with a bounded retry on 429 (the per-IP login limiter may be empty after scenario 8) ---------------------------------
# login <email> <password> -> sets TOKEN. Honours Retry-After (capped at 70 s), at most 6 attempts. Never prints the token.
login() {
  local email=$1 password=$2 attempt out headers retry body
  for attempt in 1 2 3 4 5 6; do
    body=$(printf '{"email":"%s","password":"%s"}' "$email" "$password")
    out=$(printf '%s' "$body" | curl -sS -i --max-time 30 -X POST "${API_BASE}/api/v1/auth/platform/login" \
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
    [[ $HTTP_CODE == 200 ]] || fail "a login answered HTTP $HTTP_CODE (expected 200)"
    TOKEN=$(jstr accessToken)
    [[ -n $TOKEN ]] || fail "the login answer has no accessToken"
    return 0
  done
  fail "the login was still rate limited after 6 attempts"
}

# as <token> METHOD PATH [BODY] : an authenticated call (the token never reaches the output)
as() { local token=$1; shift; call "$1" "$2" "${3-}" "Authorization: Bearer $token"; }

login "$admin_email" "$admin_password"
ADMIN_TOKEN=$TOKEN
unset admin_password

suffix=$(openssl rand -hex 3)

# ---- 0. preconditions and leftovers ---------------------------------------------------------------------------------------------
# Leftovers of a failed earlier run: active users named e2e-roles-* are deactivated (never the admin).
as "$ADMIN_TOKEN" GET "/api/v1/platform-users?email=e2e-roles-&active=true&size=100"
code 200 "list leftovers"
mapfile -t leftovers < <(values_of publicId)
for id in ${leftovers[@]+"${leftovers[@]}"}; do
  [[ -n $id ]] || continue
  as "$ADMIN_TOKEN" POST "/api/v1/platform-users/$id/deactivate"
  code 200 "deactivate a leftover"
done
# The admin must be the ONLY active, unblocked SUPER_ADMIN of the stack (otherwise the refusals of (c) cannot be tested).
as "$ADMIN_TOKEN" GET "/api/v1/platform-users?active=true&blocked=false&size=100"
code 200 "list active platform users"
holders=0
rest=$BODY
re='"roles":\[([^]]*)\]'
while [[ $rest =~ $re ]]; do
  [[ ${BASH_REMATCH[1]} == *'"SUPER_ADMIN"'* ]] && holders=$((holders + 1))
  rest=${rest#*"${BASH_REMATCH[0]}"}
done
(( holders == 1 )) || fail "the scenario needs exactly one active SUPER_ADMIN (the harness admin), the stack has $holders"
as "$ADMIN_TOKEN" GET "/api/v1/platform-users?email=$admin_email&size=1"
code 200 "find the admin"
ADMIN_ID=$(jstr publicId)
[[ -n $ADMIN_ID ]] || fail "the admin user was not found"

# ---- 1. the roles through the API ------------------------------------------------------------------------------------------------
role_id() { # role_id <scope> <name> -> prints the public id from the roles list in $BODY
  local re="\"publicId\":\"([^\"]+)\",\"scope\":\"$1\",\"tenantPublicId\":(null|\"[^\"]*\"),\"name\":\"$2\""
  [[ $BODY =~ $re ]] && printf '%s' "${BASH_REMATCH[1]}"
  return 0
}
as "$ADMIN_TOKEN" GET "/api/v1/admin/roles?scope=PLATFORM"
code 200 "list platform roles"
SUPER=$(role_id PLATFORM SUPER_ADMIN)
SUPPORT=$(role_id PLATFORM SUPPORT)
FINANCE=$(role_id PLATFORM FINANCE)
READ_ONLY=$(role_id PLATFORM READ_ONLY)
[[ -n $SUPER && -n $SUPPORT && -n $FINANCE && -n $READ_ONLY ]] || fail "a system platform role is missing from GET /api/v1/admin/roles"
as "$ADMIN_TOKEN" GET "/api/v1/admin/roles?scope=TENANT"
code 200 "list tenant roles"
VIEWER=$(role_id TENANT VIEWER)
[[ -n $VIEWER ]] || fail "the tenant role VIEWER is missing"
as "$ADMIN_TOKEN" GET "/api/v1/admin/permissions?scope=PLATFORM"
code 200 "list platform permissions"
has "$BODY" '"code":"tenants:write"' "the catalog has no tenants:write"

# the operator role: custom, can manage platform users but is NOT a SUPER_ADMIN
as "$ADMIN_TOKEN" POST /api/v1/admin/roles "{\"scope\":\"PLATFORM\",\"name\":\"e2e-operator-$suffix\",\"description\":\"E2E operator\",\"permissions\":[\"platform-users:read\",\"platform-users:write\"]}"
code 201 "create the operator role"
OPERATOR_ROLE=$(jstr publicId)
[[ -n $OPERATOR_ROLE ]] || fail "the new role has no publicId"
has "$BODY" '"system":false' "a custom role must not be a system role"

# ---- 2. users created through the API with roleIds ---------------------------------------------------------------------------------
new_user() { # new_user <label> <roles-json> -> sets USER_ID and USER_PASSWORD, USER_EMAIL (the password is never printed)
  USER_EMAIL="e2e-roles-$suffix-$1@e2e.test"
  USER_PASSWORD=$(openssl rand -hex 16)
  as "$ADMIN_TOKEN" POST /api/v1/platform-users \
    "{\"email\":\"$USER_EMAIL\",\"password\":\"$USER_PASSWORD\",\"firstName\":\"E2E\",\"lastName\":\"Roles $1\",\"roleIds\":$2}"
  code 201 "create the $1 user"
  USER_ID=$(jstr publicId)
  [[ -n $USER_ID ]] || fail "the $1 user has no publicId"
}
new_user support "[\"$SUPPORT\"]"
has "$BODY" '"roles":["SUPPORT"]' "the new user's response must list the role SUPPORT"
SUPPORT_ID=$USER_ID SUPPORT_EMAIL=$USER_EMAIL SUPPORT_PASSWORD=$USER_PASSWORD
new_user operator "[\"$OPERATOR_ROLE\"]"
OPERATOR_ID=$USER_ID OPERATOR_EMAIL=$USER_EMAIL OPERATOR_PASSWORD=$USER_PASSWORD
new_user second "[\"$SUPER\"]"
SECOND_ID=$USER_ID SECOND_EMAIL=$USER_EMAIL SECOND_PASSWORD=$USER_PASSWORD
new_user default "null"
has "$BODY" '"roles":["READ_ONLY"]' "a user created without roleIds must get READ_ONLY"
DEFAULT_ID=$USER_ID
as "$ADMIN_TOKEN" POST /api/v1/platform-users "{\"email\":\"e2e-roles-$suffix-none@e2e.test\",\"password\":\"$(openssl rand -hex 16)\",\"firstName\":\"E2E\",\"lastName\":\"None\",\"roleIds\":[]}"
code 201 "create a user with roleIds []"
has "$BODY" '"roles":[]' "roleIds [] must mean no role"
NONE_ID=$(jstr publicId)

login "$SUPPORT_EMAIL" "$SUPPORT_PASSWORD"
SUPPORT_TOKEN=$TOKEN
login "$OPERATOR_EMAIL" "$OPERATOR_PASSWORD"
OPERATOR_TOKEN=$TOKEN
login "$SECOND_EMAIL" "$SECOND_PASSWORD"
SECOND_TOKEN=$TOKEN
unset SUPPORT_PASSWORD OPERATOR_PASSWORD SECOND_PASSWORD USER_PASSWORD

# ---- (a) SUPPORT: ops:read yes, tenants:write no --------------------------------------------------------------------------------
as "$SUPPORT_TOKEN" GET /api/v1/admin/ops/outbox/summary
code 200 "(a) SUPPORT reading the outbox summary"
as "$SUPPORT_TOKEN" POST /api/v1/tenants "{}"
code 403 "(a) SUPPORT creating a tenant"
has "$BODY" '"requiredPermission":"tenants:write"' "(a) the 403 must name tenants:write"
has "$BODY" 'The required permission is missing.' "(a) the 403 must have the fixed detail"

# ---- (b) the role change applies to the next request with the SAME token -----------------------------------------------------------
as "$ADMIN_TOKEN" PUT "/api/v1/platform-users/$SUPPORT_ID/roles" "{\"roleIds\":[\"$READ_ONLY\"]}"
code 200 "(b) assigning READ_ONLY only"
has "$BODY" '"name":"READ_ONLY"' "(b) the answer must list READ_ONLY"
lacks "$BODY" '"name":"SUPPORT"' "(b) the answer must not list SUPPORT any more"
as "$SUPPORT_TOKEN" GET /api/v1/admin/ops/outbox/summary
code 200 "(b) READ_ONLY keeps ops:read"
as "$SUPPORT_TOKEN" POST /api/v1/tenants "{}"
code 403 "(b) READ_ONLY creating a tenant"
has "$BODY" '"requiredPermission":"tenants:write"' "(b) a write must still name tenants:write"
as "$ADMIN_TOKEN" PUT "/api/v1/platform-users/$SUPPORT_ID/roles" "{\"roleIds\":[\"$FINANCE\"]}"
code 200 "(b) assigning FINANCE only"
as "$SUPPORT_TOKEN" GET /api/v1/admin/ops/outbox/summary
code 403 "(b) FINANCE reading the outbox summary with the SAME token"
has "$BODY" '"requiredPermission":"ops:read"' "(b) the 403 must name ops:read"
as "$SUPPORT_TOKEN" GET /api/v1/admin/transactions
code 200 "(b) FINANCE reading transactions"
as "$ADMIN_TOKEN" PUT "/api/v1/platform-users/$SUPPORT_ID/roles" "{\"roleIds\":[\"$SUPPORT\"]}"
code 200 "(b) giving SUPPORT back"
as "$SUPPORT_TOKEN" GET /api/v1/admin/ops/outbox/summary
code 200 "(b) SUPPORT again, same token"

# ---- (d) wrong-scope grants and the single DELETE -----------------------------------------------------------------------------------
as "$ADMIN_TOKEN" POST /api/v1/admin/roles "{\"scope\":\"TENANT\",\"name\":\"e2e-bad-tenant-$suffix\",\"permissions\":[\"tenants:write\"]}"
code 422 "(d) a TENANT role with a PLATFORM permission"
as "$ADMIN_TOKEN" POST /api/v1/admin/roles "{\"scope\":\"PLATFORM\",\"name\":\"e2e-bad-platform-$suffix\",\"permissions\":[\"webhooks:read\"]}"
code 422 "(d) a PLATFORM role with a TENANT-only permission"
as "$ADMIN_TOKEN" PUT "/api/v1/platform-users/$SUPPORT_ID/roles" "{\"roleIds\":[\"$VIEWER\"]}"
code 422 "(d) a TENANT role given to a platform user"
as "$ADMIN_TOKEN" GET "/api/v1/platform-users/$SUPPORT_ID/roles"
code 200 "(d) the roles of the SUPPORT user"
has "$BODY" '"name":"SUPPORT"' "(d) a refused assignment must change nothing"
as "$ADMIN_TOKEN" POST /api/v1/admin/roles "{\"scope\":\"PLATFORM\",\"name\":\"e2e-disposable-$suffix\",\"permissions\":[\"audit:read\"]}"
code 201 "(d) create a disposable role"
DISPOSABLE=$(jstr publicId)
as "$ADMIN_TOKEN" DELETE "/api/v1/admin/roles/$DISPOSABLE"
code 204 "(d) delete the unassigned custom role"
as "$ADMIN_TOKEN" GET "/api/v1/admin/roles/$DISPOSABLE"
code 404 "(d) the deleted role"
as "$ADMIN_TOKEN" DELETE "/api/v1/admin/roles/$SUPER"
code 409 "(d) deleting a system role"
as "$ADMIN_TOKEN" DELETE "/api/v1/admin/roles/$OPERATOR_ROLE"
code 409 "(d) deleting a role that is still assigned"

# ---- (c) the last active SUPER_ADMIN ---------------------------------------------------------------------------------------------
LAST="The last active SUPER_ADMIN cannot lose the role, be deactivated or be blocked."
restore_admin() { # the operator puts the admin back if a build ever let it be reduced
  as "$OPERATOR_TOKEN" PUT "/api/v1/platform-users/$ADMIN_ID/roles" "{\"roleIds\":[\"$SUPER\"]}" || true
  as "$OPERATOR_TOKEN" POST "/api/v1/platform-users/$ADMIN_ID/unblock" || true
  as "$OPERATOR_TOKEN" POST "/api/v1/platform-users/$ADMIN_ID/activate" || true
}
refused() { # refused <token> <label> METHOD PATH [BODY] : must be 409 with the fixed text, else restore the admin and fail
  local token=$1 label=$2
  shift 2
  as "$token" "$@"
  if [[ $HTTP_CODE != 409 ]]; then
    local got=$HTTP_CODE
    restore_admin
    fail "$label answered HTTP $got (expected 409): the last SUPER_ADMIN was NOT protected (the admin was restored)"
  fi
  has "$BODY" "$LAST" "$label: the 409 must carry the fixed text"
}

# two holders now (the admin and SECOND): SECOND may be demoted by the operator
as "$OPERATOR_TOKEN" PUT "/api/v1/platform-users/$SECOND_ID/roles" "{\"roleIds\":[\"$READ_ONLY\"]}"
code 200 "(c) demoting one of two SUPER_ADMIN users"
# the admin is the last one now: protected against the operator and against itself, for all three operations
refused "$OPERATOR_TOKEN" "(c) demoting the last SUPER_ADMIN" PUT "/api/v1/platform-users/$ADMIN_ID/roles" "{\"roleIds\":[\"$READ_ONLY\"]}"
refused "$OPERATOR_TOKEN" "(c) removing every role of the last SUPER_ADMIN" PUT "/api/v1/platform-users/$ADMIN_ID/roles" '{"roleIds":[]}'
refused "$OPERATOR_TOKEN" "(c) deactivating the last SUPER_ADMIN" POST "/api/v1/platform-users/$ADMIN_ID/deactivate"
refused "$OPERATOR_TOKEN" "(c) blocking the last SUPER_ADMIN" POST "/api/v1/platform-users/$ADMIN_ID/block"
refused "$ADMIN_TOKEN" "(c) the last SUPER_ADMIN demoting itself" PUT "/api/v1/platform-users/$ADMIN_ID/roles" "{\"roleIds\":[\"$READ_ONLY\"]}"
refused "$ADMIN_TOKEN" "(c) the last SUPER_ADMIN deactivating itself" POST "/api/v1/platform-users/$ADMIN_ID/deactivate"
refused "$ADMIN_TOKEN" "(c) the last SUPER_ADMIN blocking itself" POST "/api/v1/platform-users/$ADMIN_ID/block"
as "$ADMIN_TOKEN" GET "/api/v1/platform-users/$ADMIN_ID"
code 200 "(c) the admin after the refusals"
has "$BODY" '"roles":["SUPER_ADMIN"]' "(c) the admin must still be SUPER_ADMIN"
has "$BODY" '"active":true' "(c) the admin must still be active"
has "$BODY" '"blocked":false' "(c) the admin must not be blocked"

# a second SUPER_ADMIN again: the protection lifts, SECOND may deactivate ITSELF, and the admin is the last one once more
as "$ADMIN_TOKEN" PUT "/api/v1/platform-users/$SECOND_ID/roles" "{\"roleIds\":[\"$SUPER\"]}"
code 200 "(c) making SECOND a SUPER_ADMIN again"
as "$SECOND_TOKEN" POST "/api/v1/platform-users/$SECOND_ID/deactivate"
code 200 "(c) a SUPER_ADMIN deactivating itself while another one exists"
has "$BODY" '"active":false' "(c) the self deactivation must show active=false"
refused "$OPERATOR_TOKEN" "(c) deactivating the last SUPER_ADMIN again" POST "/api/v1/platform-users/$ADMIN_ID/deactivate"
# an inactive holder never counts: blocking nobody else is needed to prove it, the admin is still protected

# ---- the audit trail of the role changes -----------------------------------------------------------------------------------------
as "$ADMIN_TOKEN" GET "/api/v1/admin/ops/audit?action=ROLE_ASSIGN&occurredFrom=$FROM&size=100"
code 200 "audit (assign)"
has "$BODY" "\"targetPublicId\":\"$SUPPORT_ID\"" "the audit trail has no ROLE_ASSIGN row for the SUPPORT user"
has "$BODY" '"targetType":"PLATFORM_USER"' "the audit rows must be aimed at a platform user"
assign_rows=$(count_of '"action":"ROLE_ASSIGN"')
as "$ADMIN_TOKEN" GET "/api/v1/admin/ops/audit?action=ROLE_UNASSIGN&occurredFrom=$FROM&size=100"
code 200 "audit (unassign)"
has "$BODY" "\"targetPublicId\":\"$SUPPORT_ID\"" "the audit trail has no ROLE_UNASSIGN row for the SUPPORT user"
as "$ADMIN_TOKEN" GET "/api/v1/admin/ops/audit?action=ROLE_CREATE&occurredFrom=$FROM&size=100"
code 200 "audit (create)"
has "$BODY" "\"targetPublicId\":\"$OPERATOR_ROLE\"" "the audit trail has no ROLE_CREATE row for the operator role"
as "$ADMIN_TOKEN" GET "/api/v1/admin/ops/audit?action=ROLE_DELETE&occurredFrom=$FROM&size=100"
code 200 "audit (delete)"
has "$BODY" "\"targetPublicId\":\"$DISPOSABLE\"" "the audit trail has no ROLE_DELETE row for the disposable role"
for forbidden in "e2e-roles-" "e2e-operator" "tenants:write" "@e2e.test"; do
  lacks "$BODY" "$forbidden" "the audit trail leaks '$forbidden'"
done

# ---- clean-up: nothing stays active, the operator role is deleted once nobody holds it ------------------------------------------
for id in "$SUPPORT_ID" "$OPERATOR_ID" "$DEFAULT_ID" "$NONE_ID"; do
  as "$ADMIN_TOKEN" POST "/api/v1/platform-users/$id/deactivate"
  code 200 "deactivate a user of the scenario"
done
as "$ADMIN_TOKEN" PUT "/api/v1/platform-users/$OPERATOR_ID/roles" '{"roleIds":[]}'
code 200 "take the operator role away"
as "$ADMIN_TOKEN" DELETE "/api/v1/admin/roles/$OPERATOR_ROLE"
code 204 "delete the operator role"
as "$ADMIN_TOKEN" GET "/api/v1/platform-users/$ADMIN_ID"
code 200 "the admin at the end"
has "$BODY" '"roles":["SUPER_ADMIN"]' "the admin must end as SUPER_ADMIN"

echo "PASS $NAME ($((SECONDS - STARTED)) s)"
echo "     SUPPORT: ops read 200, tenants write 403 (requiredPermission); READ_ONLY then FINANCE with the same token take effect on the next request; wrong-scope grants 422; one DELETE (204) and system/assigned roles 409; the last SUPER_ADMIN refused 409 for demote/deactivate/block (operator and itself) while two SUPER_ADMIN users allow a demotion and a self deactivation; $assign_rows ROLE_ASSIGN audit rows seen."
