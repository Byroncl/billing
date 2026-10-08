#!/usr/bin/env bash
# Seeds the e2e application through its REAL admin API (curl to 127.0.0.1 only): tenant, settings, API key, PAYPHONE gateway
# with the obviously fake credentials, and writes dev-tools/e2e/.session.json (mode 600, git-ignored, never printed).
# The webhook URL is https://127.0.0.1:9/e2e-webhook: it makes the WEBHOOK outbox jobs get created at final status, and the
# application's SSRF guard blocks loopback addresses, so nothing is ever sent anywhere.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ -f $ENV_FILE ]] || die "$ENV_FILE not found: run dev-tools/e2e/up.sh first"

# Read the platform admin credentials from the generated env file without echoing them (bash only).
admin_email="" admin_password=""
while IFS='=' read -r key value; do
  case $key in
    PLATFORM_ADMIN_EMAIL) admin_email=$value ;;
    PLATFORM_ADMIN_PASSWORD) admin_password=$value ;;
  esac
done <"$ENV_FILE"
[[ -n $admin_email && -n $admin_password ]] || die "the env file lacks the platform admin values"

echo "1/6 Platform login..."
export E2E_ADMIN_EMAIL=$admin_email E2E_ADMIN_PASSWORD=$admin_password
call POST /api/v1/auth/platform/login "$(node "$JSONX" obj email=@E2E_ADMIN_EMAIL password=@E2E_ADMIN_PASSWORD)"
unset E2E_ADMIN_EMAIL E2E_ADMIN_PASSWORD admin_password
expect_code "platform login" 200
admin_token=$(jget accessToken) || die "the login answer has no accessToken"
auth="Authorization: Bearer $admin_token"

suffix=$(openssl rand -hex 3)
echo "2/6 Tenant..."
call POST /api/v1/tenants "{\"name\":\"E2E Shop $suffix\",\"slug\":\"e2e-shop-$suffix\",\"email\":\"shop-$suffix@e2e.test\"}" "$auth"
expect_code "create tenant" 201
tenant=$(jget publicId) || die "the tenant answer has no publicId"

echo "3/6 Tenant settings (allowedOrigins $DEMO_ORIGIN, webhook URL, webhook secret)..."
call PUT "/api/v1/tenants/$tenant/settings" "{\"webhookUrl\":\"https://127.0.0.1:9/e2e-webhook\",\"allowedOrigins\":[\"$DEMO_ORIGIN\"]}" "$auth"
expect_code "put settings" 200
call POST "/api/v1/tenants/$tenant/settings/webhook-secret" "" "$auth"
expect_code "webhook secret" 200 # the secret in the answer is discarded: nothing is ever delivered

echo "4/6 API key (scopes transactions:create, transactions:read)..."
call POST "/api/v1/tenants/$tenant/api-keys" '{"name":"e2e key","scopes":["transactions:create","transactions:read"]}' "$auth"
expect_code "create API key" 201
secret_key=$(jget secret) || die "the API key answer has no secret"
public_key=$(jget publicKey) || die "the API key answer has no publicKey"

echo "5/6 PAYPHONE catalog gateway..."
call POST /api/v1/gateways '{"code":"PAYPHONE","name":"Payphone (e2e)"}' "$auth"
if [[ $HTTP_CODE == 409 ]]; then
  call GET "/api/v1/gateways?code=PAYPHONE" "" "$auth"
  expect_code "list gateways" 200
  gateway=$(jget content.0.publicId) || die "PAYPHONE already exists but could not be read"
else
  expect_code "create gateway" 201
  gateway=$(jget publicId) || die "the gateway answer has no publicId"
fi

echo "6/6 Enable PAYPHONE for the tenant (fake credentials e2e-token / e2e-store)..."
call POST "/api/v1/tenants/$tenant/gateways" "{\"gatewayPublicId\":\"$gateway\",\"credentials\":{\"token\":\"e2e-token\",\"storeId\":\"e2e-store\"}}" "$auth"
expect_code "enable gateway" 201

E2E_SECRET_KEY=$secret_key E2E_PUBLIC_KEY=$public_key E2E_TENANT=$tenant E2E_API_BASE=$API_BASE \
  node "$JSONX" session "$SESSION_FILE"
echo "Seeded. Session written to dev-tools/e2e/.session.json (mode 600, not printed)."
echo "Next: bash dev-tools/e2e/run-e2e.sh"
