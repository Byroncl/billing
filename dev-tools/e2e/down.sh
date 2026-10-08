#!/usr/bin/env bash
# Stops the demo server, removes the e2e compose project (containers, network, volume) and every generated file, then
# verifies that nothing of kodicia-e2e remains. Touches no other project. Built images are NOT removed (reported instead).
set -euo pipefail
# shellcheck source=lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

if [[ -f $DEMO_PID_FILE ]]; then
  pid=$(<"$DEMO_PID_FILE")
  cmdline=""
  # cmdline is NUL separated: reading up to the first NUL gives the executable (only kill what is really a jwebserver).
  if [[ $pid =~ ^[0-9]+$ && -r /proc/$pid/cmdline ]]; then
    read -r -d '' cmdline <"/proc/$pid/cmdline" || true
  fi
  if [[ $cmdline == *jwebserver* ]]; then
    kill "$pid" && echo "Stopped the demo server (PID $pid)."
  else
    echo "The demo server from the PID file is not running."
  fi
  rm -f "$DEMO_PID_FILE"
fi

created_placeholder=0
if [[ ! -f $ENV_FILE ]]; then
  # compose still interpolates the file on `down`: placeholders are enough and hold nothing real.
  created_placeholder=1
  printf '%s\n' DB_USERNAME=x DB_PASSWORD=x GATEWAY_CREDENTIALS_KEY=x JWT_SECRET=x PLATFORM_ADMIN_EMAIL=x PLATFORM_ADMIN_PASSWORD=x >"$ENV_FILE"
fi
echo "Removing the kodicia-e2e project (containers, network, volume)..."
dc down -v --remove-orphans 2>&1 | tail -n 15 || true
rm -f "$ENV_FILE" "$SESSION_FILE" "$DEMO_PID_FILE" "$E2E_DIR"/.tmp-* "$E2E_DIR"/*.log
[[ $created_placeholder == 1 ]] && echo "(the env file was already gone: placeholders were used and removed)"

leftovers=0
while read -r name; do
  [[ $name == kodicia-e2e* ]] && { echo "LEFTOVER container: $name" >&2; leftovers=1; }
done < <(docker ps -a --format '{{.Names}}')
while read -r name; do
  [[ $name == kodicia-e2e* ]] && { echo "LEFTOVER network: $name" >&2; leftovers=1; }
done < <(docker network ls --format '{{.Name}}')
while read -r name; do
  [[ $name == kodicia-e2e* ]] && { echo "LEFTOVER volume: $name" >&2; leftovers=1; }
done < <(docker volume ls --format '{{.Name}}')
[[ $leftovers == 0 ]] || die "something of kodicia-e2e remains (listed above)"

echo "Clean: no container, network or volume of kodicia-e2e remains; generated files removed."
while read -r image; do
  [[ $image == kodicia-e2e-app* ]] && echo "Note: the built image $image remains (remove it with: docker rmi $image)"
done < <(docker images --format '{{.Repository}}:{{.Tag}}')
exit 0
