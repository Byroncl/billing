#!/bin/sh
# Kodicia billing: prove that the latest backup can be restored (T39c). Runs inside kodicia-billing-backup:16 (postgres:16-alpine + openssl) through
#   docker compose -f docker-compose.yml -f docker-compose.backup.yml --profile restore-verify run --rm restore-verify
# (see docker-compose.backup.yml). The container has NO network and the backup volume is mounted read-only, so this can never
# reach or modify the live database: it starts its own throwaway PostgreSQL server on a unix socket in a tmpfs, restores the
# newest dump into a throwaway database, compares row counts with the manifest written at dump time, prints PASS or FAIL and
# throws everything away. Exit code 0 = PASS, 1 = FAIL, 2 = bad usage.
#
# Optional: RESTORE_MANIFEST=<manifest file name inside the volume> to check a specific backup instead of the newest;
# BACKUP_PASSPHRASE when the backup is encrypted (the manifest says encrypted=yes; the image has openssl, plain postgres:16-alpine does not).
#
# Count rule: the dump runs while the application may write, so the manifest holds a count before and after the dump;
# the restored count must lie between them (inclusive). A table absent at dump time (-1) must be absent after restore.
set -eu

BACKUP_DIR="${BACKUP_DIR:-/backups}"
SCRATCH="${SCRATCH:-/scratch}"
RESTORE_MANIFEST="${RESTORE_MANIFEST:-}"
BACKUP_PASSPHRASE="${BACKUP_PASSPHRASE:-}"
DBNAME=kodicia_restore_verify
SOCK="$SCRATCH/sock"
DATA="$SCRATCH/data"
WORK="$SCRATCH/work"

started=0
fail() { echo "FAIL: $*"; exit 1; }
as_pg() { su-exec postgres "$@"; }

cleanup() {
  if [ "$started" = 1 ]; then as_pg pg_ctl -D "$DATA" -m immediate -w stop >/dev/null 2>&1 || true; fi
  rm -rf -- "$DATA" "$SOCK" "$WORK" 2>/dev/null || true
}
trap cleanup EXIT

# Select the manifest.
if [ -n "$RESTORE_MANIFEST" ]; then
  case "$RESTORE_MANIFEST" in */*|.*) fail "RESTORE_MANIFEST must be a plain file name" ;; esac
  manifest="$BACKUP_DIR/$RESTORE_MANIFEST"
else
  manifest=""
  for m in "$BACKUP_DIR"/kodicia-*.manifest; do
    [ -f "$m" ] && manifest="$m"
  done
fi
[ -n "$manifest" ] && [ -f "$manifest" ] || fail "no kodicia-*.manifest found in the backup volume"
echo "checking backup: $(basename "$manifest")"

mval() { while IFS== read -r k v; do if [ "$k" = "$1" ]; then echo "$v"; return 0; fi; done <"$manifest"; return 1; }

dump_file=$(mval dump_file) || fail "manifest has no dump_file"
want_sha=$(mval dump_sha256) || fail "manifest has no dump_sha256"
encrypted=$(mval encrypted) || encrypted=no
case "$dump_file" in */*|.*|'') fail "manifest dump_file is not a plain file name" ;; esac
dump="$BACKUP_DIR/$dump_file"
[ -f "$dump" ] || fail "dump file $dump_file is missing"

# 1. Integrity of the stored file.
got_sha=$(sha256sum "$dump")
got_sha=${got_sha%% *}
[ "$got_sha" = "$want_sha" ] || fail "checksum mismatch for $dump_file (file damaged or replaced)"
echo "checksum ok"

# 2. Private working copy (decrypted when needed), readable by the postgres user only.
mkdir -p "$WORK"
if [ "$encrypted" = yes ]; then
  command -v openssl >/dev/null 2>&1 || fail "backup is encrypted but openssl is not available in this image"
  [ -n "$BACKUP_PASSPHRASE" ] || fail "backup is encrypted: set BACKUP_PASSPHRASE"
  export BACKUP_PASSPHRASE
  openssl enc -d -aes-256-cbc -pbkdf2 -pass env:BACKUP_PASSPHRASE -in "$dump" -out "$WORK/restore.dump" || fail "decryption failed (wrong passphrase or damaged file)"
else
  cp -- "$dump" "$WORK/restore.dump"
fi
chown -R postgres:postgres "$SCRATCH"

# 3. Throwaway server: unix socket only, no TCP, data in the tmpfs.
mkdir -p "$SOCK"
chown postgres:postgres "$SOCK"
as_pg initdb -D "$DATA" -U postgres -A trust --no-sync --no-locale -E UTF8 >/dev/null || fail "could not initialise the throwaway server"
as_pg pg_ctl -D "$DATA" -w -l "$SCRATCH/server.log" -o "-c listen_addresses= -c unix_socket_directories=$SOCK -c fsync=off" start >/dev/null || fail "throwaway server did not start"
started=1
export PGHOST="$SOCK" PGUSER=postgres
as_pg createdb "$DBNAME" || fail "could not create the throwaway database"

# 4. Restore. Any error fails the check.
as_pg pg_restore --no-owner --no-privileges --exit-on-error -d "$DBNAME" "$WORK/restore.dump" || fail "pg_restore failed (dump is corrupt or incompatible)"
echo "restore ok"

# 5. Compare counts.
bad=0
tables=""
while IFS== read -r k v; do
  case "$k" in count.*.before) t=${k#count.}; t=${t%.before}; tables="$tables $t" ;; esac
done <"$manifest"
[ -n "$tables" ] || fail "manifest has no counts"
for t in $tables; do
  case "$t" in *[!a-z0-9_]*) fail "manifest has an invalid table name" ;; esac
  b=$(mval "count.$t.before") || fail "manifest lacks count.$t.before"
  a=$(mval "count.$t.after") || fail "manifest lacks count.$t.after"
  r=$(as_pg psql -X -q -A -t -d "$DBNAME" -c "select case when to_regclass('public.$t') is null then -1 else (xpath('/row/c/text()', query_to_xml('select count(*) as c from public.$t', false, true, '')))[1]::text::bigint end")
  if [ "$b" -le "$a" ]; then lo=$b; hi=$a; else lo=$a; hi=$b; fi
  if [ "$r" -ge "$lo" ] && [ "$r" -le "$hi" ]; then
    echo "  ok   $t: restored=$r manifest=$b..$a"
  else
    echo "  DIFF $t: restored=$r manifest=$b..$a"
    bad=1
  fi
done
[ "$bad" = 0 ] || fail "row counts differ from the manifest"

echo "PASS: $dump_file restored into a throwaway database and every count matches the manifest"
exit 0
