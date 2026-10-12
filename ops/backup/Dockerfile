# Backup image (T39e): postgres:16-alpine (pg_dump 16, psql, pg_restore, su-exec) plus openssl, so backup.sh can encrypt dumps
# (aes-256-cbc, pbkdf2) and restore-verify.sh can decrypt them. Both scripts are mounted from ops/backup at run time, not baked
# in, so a script fix needs no rebuild. Build: docker compose -f docker-compose.yml -f docker-compose.backup.yml build backup
FROM postgres:16-alpine

# openssl only: nothing else is installed, and no cache is kept. Pin the Alpine branch of the base image, not a package version.
RUN apk add --no-cache openssl \
 && openssl version
