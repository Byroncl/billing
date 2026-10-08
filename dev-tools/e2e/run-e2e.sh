#!/usr/bin/env bash
# Runs the e2e scenarios (driver.mjs) against the seeded stack. Prints PASS/FAIL lines without secrets; exits non-zero
# when any scenario fails. Scenarios run in a fixed order; the fake Payphone is reset before each one that needs a clean state.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $SESSION_FILE ]] || die "$SESSION_FILE not found: run dev-tools/e2e/up.sh and dev-tools/e2e/seed.sh first"
command -v node >/dev/null || die "node is not installed"

HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$API_BASE/actuator/health/readiness" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the application is not ready (HTTP $HTTP_CODE at $API_BASE): is the stack up?"
HTTP_CODE=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$FAKE_BASE/fake/links" || echo 000)
[[ $HTTP_CODE == 200 ]] || die "the fake Payphone is not answering (HTTP $HTTP_CODE at $FAKE_BASE)"

exec node "$E2E_DIR/driver.mjs"
