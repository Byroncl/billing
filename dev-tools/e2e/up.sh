#!/usr/bin/env bash
# Starts the dev-only e2e stack (project kodicia-e2e): database, fake Payphone, the real application built from the repo
# Dockerfile. Generates throwaway secrets into dev-tools/e2e/.env.e2e (mode 600, git-ignored). Prints no secret value.
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

command -v docker >/dev/null || die "docker is not installed"
command -v openssl >/dev/null || die "openssl is not installed"
command -v node >/dev/null || die "node is not installed"

echo "Checking the ports (all on 127.0.0.1)..."
for p in $DB_PORT $APP_PORT $FAKE_PORT; do
  if port_busy "$p"; then
    die "port $p is busy. Is the e2e stack already up? Run dev-tools/e2e/down.sh first, or free the port."
  fi
  echo "  port $p is free"
done
if port_busy $DEMO_PORT; then
  echo "  WARNING: port $DEMO_PORT (demo page server) is busy; demo.sh will not start until it is free"
else
  echo "  port $DEMO_PORT is free"
fi

if [[ -f $ENV_FILE ]]; then
  echo "Reusing $ENV_FILE (generated earlier; down.sh removes it)."
else
  echo "Generating throwaway secrets into $ENV_FILE (mode 600, git-ignored)..."
  umask 077
  db_password=$(openssl rand -hex 16)
  admin_password=$(openssl rand -base64 24)
  admin_password=${admin_password//[^A-Za-z0-9]/}
  {
    echo "DB_USERNAME=kodicia_e2e"
    echo "DB_NAME=kodicia_e2e"
    echo "DB_PASSWORD=$db_password"
    echo "GATEWAY_CREDENTIALS_KEY=$(openssl rand -base64 32)"
    echo "JWT_SECRET=$(openssl rand -base64 48)"
    echo "PLATFORM_ADMIN_EMAIL=admin@e2e.test"
    echo "PLATFORM_ADMIN_PASSWORD=$admin_password"
  } >"$ENV_FILE"
  chmod 600 "$ENV_FILE"
  unset db_password admin_password
fi

dc config -q || die "the compose file or the env file is invalid"

echo "Building the application image (first run downloads Maven dependencies inside the build; it can take a few minutes)..."
dc build 2>&1 | tail -n 15
echo "Starting the stack..."
dc up -d 2>&1 | tail -n 15

echo "Waiting for the containers to be healthy (up to 5 minutes)..."
deadline=$((SECONDS + 300))
for name in kodicia-e2e-db kodicia-e2e-payphone-fake kodicia-e2e-app; do
  while true; do
    health=$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$name" 2>/dev/null || echo missing)
    [[ $health == healthy ]] && break
    if [[ $health == exited || $health == dead || $health == unhealthy || $health == missing ]]; then
      echo "Last log lines of $name (the logs hold no secrets):" >&2
      docker logs --tail 20 "$name" >&2 || true
      die "$name is $health"
    fi
    (( SECONDS < deadline )) || die "timeout waiting for $name (state: $health)"
    sleep 3
  done
  echo "  $name is healthy"
done

echo "The e2e stack is up: app http://127.0.0.1:$APP_PORT, fake Payphone $FAKE_BASE, database 127.0.0.1:$DB_PORT."
echo "Next: bash dev-tools/e2e/seed.sh"
