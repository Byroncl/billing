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

# Scenarios 1 to 8 (node driver), then scenario 9 (bash and curl, T38b: support tools). Scenario 9 runs last because it needs
# the platform login, which scenario 8 may have emptied (it waits for the limiter and retries once). Both always run; the exit
# code is non-zero when either fails.
status=0
node "$E2E_DIR/driver.mjs" || status=1
bash "$E2E_DIR/scenario9-support-tools.sh" || status=1
exit $status
