#!/usr/bin/env bash
# FOR THE USER ONLY. Seeds YOUR OWN running stack (against the REAL Payphone) so the widget demo can make a real payment.
# It reads everything from the PROCESS ENVIRONMENT (it never reads a .env file) and never prints a value:
#   TOKEN_PAYPHONE, STORE_ID_PAYPHONE   your Payphone credentials (stored encrypted by the application)
#   ADMIN_EMAIL, ADMIN_PASSWORD         a platform admin of that stack
#   API_BASE                            for example http://127.0.0.1:8080
# Creates a tenant (unique suffix), allowedOrigins http://localhost:8099, an API key, the PAYPHONE catalog gateway (if
# missing), enables it with your credentials, writes dev-tools/e2e/.session.json (mode 600, git-ignored) and creates one
# fresh checkout session of $DEMO_AMOUNT (default 0.01 USD) like seed.sh + demo.sh. See dev-tools/e2e/README.md.
set -euo pipefail

missing=()
for v in TOKEN_PAYPHONE STORE_ID_PAYPHONE ADMIN_EMAIL ADMIN_PASSWORD API_BASE; do
  [[ -n ${!v:-} ]] || missing+=("$v")
done
if (( ${#missing[@]} > 0 )); then
  echo "ERROR: missing environment variable(s): ${missing[*]}" >&2
  echo "Set them in your own shell (never in a file in this repository), then run this script again." >&2
  exit 1
fi
API_BASE=${API_BASE%/}
export API_BASE
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

echo "1/7 Platform login at $API_BASE ..."
call POST /api/v1/auth/platform/login "$(node "$JSONX" obj email=@ADMIN_EMAIL password=@ADMIN_PASSWORD)"
expect_code "platform login" 200
admin_token=$(jget accessToken) || die "the login answer has no accessToken"
auth="Authorization: Bearer $admin_token"

suffix=$(openssl rand -hex 3)
echo "2/7 Tenant..."
call POST /api/v1/tenants "{\"name\":\"Live Test $suffix\",\"slug\":\"live-test-$suffix\",\"email\":\"live-$suffix@example.com\"}" "$auth"
expect_code "create tenant" 201
tenant=$(jget publicId) || die "the tenant answer has no publicId"

echo "3/7 Tenant settings (allowedOrigins $DEMO_ORIGIN)..."
call PUT "/api/v1/tenants/$tenant/settings" "{\"allowedOrigins\":[\"$DEMO_ORIGIN\"]}" "$auth"
expect_code "put settings" 200

echo "4/7 API key..."
call POST "/api/v1/tenants/$tenant/api-keys" '{"name":"live test key","scopes":["transactions:create","transactions:read"]}' "$auth"
expect_code "create API key" 201
secret_key=$(jget secret) || die "the API key answer has no secret"
public_key=$(jget publicKey) || die "the API key answer has no publicKey"

echo "5/7 PAYPHONE catalog gateway (created only if missing)..."
call POST /api/v1/gateways '{"code":"PAYPHONE","name":"Payphone"}' "$auth"
if [[ $HTTP_CODE == 409 ]]; then
  call GET "/api/v1/gateways?code=PAYPHONE" "" "$auth"
  expect_code "list gateways" 200
  gateway=$(jget content.0.publicId) || die "PAYPHONE exists but could not be read"
else
  expect_code "create gateway" 201
  gateway=$(jget publicId) || die "the gateway answer has no publicId"
fi

echo "6/7 Enable PAYPHONE for the tenant with your credentials..."
call POST "/api/v1/tenants/$tenant/gateways" "$(node "$JSONX" obj "gatewayPublicId=$gateway" credentials.token=@TOKEN_PAYPHONE credentials.storeId=@STORE_ID_PAYPHONE)" "$auth"
expect_code "enable gateway" 201

E2E_SECRET_KEY=$secret_key E2E_PUBLIC_KEY=$public_key E2E_TENANT=$tenant E2E_API_BASE=$API_BASE \
  node "$JSONX" session "$SESSION_FILE"

echo "7/7 One fresh checkout session ($(printf '%s' "${DEMO_AMOUNT:-0.01}") USD)..."
create_session "$secret_key" "live-$(openssl rand -hex 4)" "${DEMO_AMOUNT:-0.01}"

echo
echo "Paste these into the demo page (start it with: bash dev-tools/e2e/demo.sh, which also makes a new token on demand):"
echo "api-base  : $API_BASE"
echo "public key: $public_key"
echo "token     : $SESSION_TOKEN   (one-time, expires in 15 minutes)"
