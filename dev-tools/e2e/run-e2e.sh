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

# Scenario 12 (bash and curl, T40b2: roles and permissions) runs after the others (number 11 is reserved for the refunds
# scenario of another line of work). It logs in with a bounded retry on 429, creates its own users and roles with unique names,
# and deactivates them at the end, so it can run again on a used stack. It always runs; any FAIL makes the exit code non-zero.
rc4=0
bash "$(dirname "$0")/scenario12-roles-permissions.sh" || rc4=$?

if [[ $rc1 == 0 && $rc2 == 0 && $rc3 == 0 && $rc4 == 0 ]]; then
  echo "E2E: all scenarios passed (1 to 10 and 12)"
  exit 0
fi
echo "E2E: FAILED (phase 1 exit code $rc1, phase 2 exit code $rc2, scenario 10 exit code $rc3, scenario 12 exit code $rc4)"
exit 1
