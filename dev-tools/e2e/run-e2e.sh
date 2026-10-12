#!/usr/bin/env bash
# Runs the e2e scenarios (driver.mjs) against the seeded stack. Prints PASS/FAIL lines without secrets; exits non-zero
# when any scenario fails. Scenarios run in a fixed order; the fake Payphone is reset before each one that needs a clean state.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $SESSION_FILE ]] || die "$SESSION_FILE not found: run dev-tools/e2e/up.sh and dev-tools/e2e/seed.sh first"
command -v node >/dev/null || die "node is not installed"

# The actuator lives on the management port, which is not published to the host (T39a): readiness is read from the
# container's own healthcheck (it probes /actuator/health/readiness on the management port inside the container).
APP_HEALTH=$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' kodicia-e2e-app 2>/dev/null || echo missing)
[[ $APP_HEALTH == healthy ]] || die "the application is not ready (container state: $APP_HEALTH): is the stack up?"
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$FAKE_BASE/fake/links" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the fake Payphone is not answering (HTTP $HTTP_CODE at $FAKE_BASE)"

# Phase 1: scenarios 1 to 8 and the "before the key switch" baseline of scenario 9 (only k0 exists).
rc1=0
node "$E2E_DIR/driver.mjs" --phase 1 || rc1=$?

# Between the phases (scenario 9): a second key is generated into .env.e2e (never printed), made the active one, and ONLY the
# application container is recreated. Done even when phase 1 had failures, so the result of scenario 9 is always reported.
echo "--- scenario 9 setup: second encryption key, application container recreated ---"
switch_to_second_key

# Phase 2: scenario 9 (key rotation) against the recreated application.
rc2=0
node "$E2E_DIR/driver.mjs" --phase 2 || rc2=$?

# Scenario 10 (bash and curl, T38b: support tools) runs last: it needs the platform login, which scenario 8 may have emptied
# (it waits for the limiter and retries once), and it works the same with one or two encryption keys. It always runs; the exit
# code is non-zero when any part fails.
rc3=0
bash "$E2E_DIR/scenario10-support-tools.sh" || rc3=$?

# Scenario 11 (bash and curl, T35a: refunds) runs after scenario 10 with the same needs (platform login, one or two keys). It always
# runs too; an e2e run after 19:55 Ecuador time can only check the closed-window refusal (the scenario says so).
rc4=0
bash "$E2E_DIR/scenario11-refunds.sh" || rc4=$?

# Scenario 12 (bash and curl, T40b2: roles and permissions) runs last. It logs in with a bounded retry on 429, creates its own
# users and roles with unique names, and deactivates them at the end, so it can run again on a used stack. It always runs; any
# FAIL makes the exit code non-zero.
rc5=0
bash "$E2E_DIR/scenario12-roles-permissions.sh" || rc5=$?

# Scenario 13 (bash and curl, T40c: the tenant portal) runs after scenario 12. It needs the platform login (bounded retry on 429), the
# tenant login and the fake Payphone, creates its own tenants, users and role with unique names, and deactivates the users and
# deletes the role at the end, so it can run again on a used stack. It always runs; any FAIL makes the exit code non-zero.
rc6=0
bash "$E2E_DIR/scenario13-tenant-portal.sh" || rc6=$?

# Scenario 14 (bash and curl, tenant-portal-v1 T1: refunds through the tenant portal) runs after scenario 13 with the same needs
# (platform login, tenant login, the fake Payphone). It creates its own tenants, users and refunds with unique names and deactivates
# the users at the end. It always runs; any FAIL makes the exit code non-zero.
rc7=0
bash "$E2E_DIR/scenario14-tenant-refunds.sh" || rc7=$?

# Scenario 15 (bash and curl, tenant-portal-v1 T3: refresh token and per-tenant CORS) runs after scenario 14 with the same needs
# (platform login, tenant login). It creates its own tenants and users with unique names and deactivates the users at the end. It
# always runs; any FAIL makes the exit code non-zero.
rc8=0
bash "$E2E_DIR/scenario15-tenant-session.sh" || rc8=$?

# Scenario 16 (bash and curl, tenant-portal-v1 T2: users and roles from the portal, last-OWNER rule) runs after scenario 15. It
# creates its own tenants and users with unique names, deactivates every user but the sole OWNER of each tenant (the rule forbids
# it) and always runs; any FAIL makes the exit code non-zero.
rc9=0
bash "$E2E_DIR/scenario16-tenant-users.sh" || rc9=$?

if [[ $rc1 == 0 && $rc2 == 0 && $rc3 == 0 && $rc4 == 0 && $rc5 == 0 && $rc6 == 0 && $rc7 == 0 && $rc8 == 0 && $rc9 == 0 ]]; then
  echo "E2E: all 16 scenarios passed"
  exit 0
fi
echo "E2E: FAILED (phase 1 exit code $rc1, phase 2 exit code $rc2, scenario 10 exit code $rc3, scenario 11 exit code $rc4, scenario 12 exit code $rc5, scenario 13 exit code $rc6, scenario 14 exit code $rc7, scenario 15 exit code $rc8, scenario 16 exit code $rc9)"
exit 1
