#!/bin/sh
# Kodicia billing: periodic PostgreSQL backup (T39c). Runs inside kodicia-billing-backup:16 = postgres:16-alpine + openssl (ops/backup/Dockerfile, see docker-compose.backup.yml).
#
# Every BACKUP_INTERVAL_SECONDS (default 86400 = daily) it writes, into BACKUP_DIR:
#   kodicia-<UTC timestamp>.dump        pg_dump custom format (or .dump.enc when BACKUP_PASSPHRASE is set AND openssl exists)
#   kodicia-<UTC timestamp>.manifest    key=value file: dump checksum plus row counts taken just before and just after the dump
# Files are written under a hidden temporary name and renamed when complete, so a reader never sees a partial dump.
# Old kodicia-* files are deleted after a SUCCESSFUL backup when older than BACKUP_RETENTION_DAYS (default 14).
#
# Connection: the standard libpq variables PGHOST (default db), PGPORT (5432), PGUSER, PGPASSWORD, PGDATABASE. Credentials
# are never printed; they travel only in the environment of this container.
# Optional: BACKUP_RUN_ONCE=1 (take one backup and exit, non-zero on failure), BACKUP_COUNT_TABLES (space separated).
#
# Encryption (fail closed, T39d; image with openssl, T39e): plain postgres:16-alpine has NO openssl. Without BACKUP_PASSPHRASE plus openssl the
# script REFUSES to write a dump unless BACKUP_ALLOW_UNENCRYPTED=true is set explicitly (then it warns loudly on start and
# for every dump). Refusal never deletes old backups.
set -eu

BACKUP_DIR="${BACKUP_DIR:-/backups}"
BACKUP_INTERVAL_SECONDS="${BACKUP_INTERVAL_SECONDS:-86400}"
BACKUP_RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
BACKUP_COUNT_TABLES="${BACKUP_COUNT_TABLES:-flyway_schema_history tenants users transactions transaction_events outbox_jobs gateways}"
BACKUP_RUN_ONCE="${BACKUP_RUN_ONCE:-0}"
BACKUP_PASSPHRASE="${BACKUP_PASSPHRASE:-}"
BACKUP_ALLOW_UNENCRYPTED="${BACKUP_ALLOW_UNENCRYPTED:-false}"
export PGHOST="${PGHOST:-db}"
export PGPORT="${PGPORT:-5432}"
: "${PGUSER:?PGUSER is required}"
: "${PGPASSWORD:?PGPASSWORD is required}"
: "${PGDATABASE:?PGDATABASE is required}"
export PGUSER PGPASSWORD PGDATABASE

umask 077

log() { echo "backup $(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }

case "$BACKUP_INTERVAL_SECONDS" in ''|*[!0-9]*) log "ERROR BACKUP_INTERVAL_SECONDS must be a number"; exit 2 ;; esac
case "$BACKUP_RETENTION_DAYS" in ''|*[!0-9]*) log "ERROR BACKUP_RETENTION_DAYS must be a number"; exit 2 ;; esac
for t in $BACKUP_COUNT_TABLES; do
  case "$t" in ''|*[!a-z0-9_]*) log "ERROR invalid table name in BACKUP_COUNT_TABLES"; exit 2 ;; esac
done

# Fail closed (T39d): the dumps hold personal data and encrypted secrets, so an unencrypted dump is written ONLY when the
# operator opted in explicitly with BACKUP_ALLOW_UNENCRYPTED=true. Without encryption and without opt-in the script refuses
# (run-once: exit 1; loop mode: keeps looping, writes nothing, deletes nothing).
ENCRYPT=no
REFUSE=0
if [ -n "$BACKUP_PASSPHRASE" ] && command -v openssl >/dev/null 2>&1; then
  ENCRYPT=yes
else
  if [ -n "$BACKUP_PASSPHRASE" ]; then
    reason="BACKUP_PASSPHRASE is set but openssl is NOT available in this image: encryption is impossible."
  else
    reason="BACKUP_PASSPHRASE is not set: encryption is not configured."
  fi
  if [ "$BACKUP_ALLOW_UNENCRYPTED" = true ]; then
    log "WARNING $reason"
    log "WARNING ************************************************************"
    log "WARNING BACKUP_ALLOW_UNENCRYPTED=true: dumps are written UNENCRYPTED."
    log "WARNING They contain personal data and encrypted secrets: protect the volume and every off-host copy."
    log "WARNING ************************************************************"
  else
    REFUSE=1
    log "ERROR $reason"
    log "ERROR REFUSING to write unencrypted dumps. Use an image with openssl plus BACKUP_PASSPHRASE, or set"
    log "ERROR BACKUP_ALLOW_UNENCRYPTED=true to accept unencrypted dumps explicitly. No backup is being taken."
  fi
fi

mkdir -p "$BACKUP_DIR"

# Prints the row count of one table, or -1 when the table does not exist.
count_table() {
  psql -X -q -A -t -v ON_ERROR_STOP=1 -c \
    "select case when to_regclass('public.$1') is null then -1 else (xpath('/row/c/text()', query_to_xml('select count(*) as c from public.$1', false, true, '')))[1]::text::bigint end"
}

# Appends "count.<table>.<phase>=<n>" lines to the file given as $2.
write_counts() {
  for t in $BACKUP_COUNT_TABLES; do
    n=$(count_table "$t") || return 1
    echo "count.$t.$1=$n" >>"$2"
  done
}

prune() {
  # Only after a successful backup: a failing database never makes the old backups disappear.
  find "$BACKUP_DIR" -maxdepth 1 -type f -name 'kodicia-*' -mtime +"$BACKUP_RETENTION_DAYS" -exec rm -f -- {} + || true
  find "$BACKUP_DIR" -maxdepth 1 -type f -name '.kodicia-*.part' -mtime +1 -exec rm -f -- {} + || true
}

take_backup() {
  ts=$(date -u +%Y%m%dT%H%M%SZ)
  base="kodicia-$ts"
  part="$BACKUP_DIR/.$base.dump.part"
  mpart="$BACKUP_DIR/.$base.manifest.part"
  rm -f -- "$part" "$mpart"

  : >"$mpart"
  write_counts before "$mpart" || { rm -f -- "$part" "$mpart"; return 1; }
  if ! pg_dump -Fc --no-owner -f "$part"; then
    rm -f -- "$part" "$mpart"
    return 1
  fi
  write_counts after "$mpart" || { rm -f -- "$part" "$mpart"; return 1; }

  final="$BACKUP_DIR/$base.dump"
  if [ "$ENCRYPT" = yes ]; then
    final="$BACKUP_DIR/$base.dump.enc"
    if ! openssl enc -aes-256-cbc -pbkdf2 -salt -pass env:BACKUP_PASSPHRASE -in "$part" -out "$part.enc"; then
      rm -f -- "$part" "$part.enc" "$mpart"
      return 1
    fi
    rm -f -- "$part"
    part="$part.enc"
  fi

  sum=$(sha256sum "$part")
  sum=${sum%% *}
  bytes=$(wc -c <"$part")
  bytes=$(echo "$bytes" | tr -d ' ')
  {
    echo "format=1"
    echo "created_utc=$ts"
    echo "dump_file=$(basename "$final")"
    echo "dump_sha256=$sum"
    echo "dump_bytes=$bytes"
    echo "encrypted=$ENCRYPT"
    cat "$mpart"
  } >"$BACKUP_DIR/.$base.manifest.tmp"
  rm -f -- "$mpart"
  # Dump first, manifest last: a manifest without a dump never exists, a dump without manifest is only a crash window.
  mv -- "$part" "$final"
  mv -- "$BACKUP_DIR/.$base.manifest.tmp" "$BACKUP_DIR/$base.manifest"
  log "OK wrote $(basename "$final") ($bytes bytes, encrypted=$ENCRYPT)"
  prune
}

stop=0
trap 'stop=1' TERM INT

while :; do
  if [ "$REFUSE" = 1 ]; then
    log "ERROR refused: no encryption and BACKUP_ALLOW_UNENCRYPTED is not true; nothing written, old backups kept"
    if [ "$BACKUP_RUN_ONCE" = 1 ]; then exit 1; fi
  else
    if [ "$ENCRYPT" = no ]; then log "WARNING taking an UNENCRYPTED dump (BACKUP_ALLOW_UNENCRYPTED=true)"; fi
    if ! take_backup; then
      log "ERROR backup failed (database unreachable or pg_dump error); old backups kept"
      if [ "$BACKUP_RUN_ONCE" = 1 ]; then exit 1; fi
    fi
  fi
  if [ "$BACKUP_RUN_ONCE" = 1 ]; then exit 0; fi
  sleep "$BACKUP_INTERVAL_SECONDS" &
  wait $! || true
  if [ "$stop" = 1 ]; then log "stopping"; exit 0; fi
done
