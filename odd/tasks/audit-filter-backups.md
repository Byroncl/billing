# Feature: audit-filter-backups

Locator: `odd/tasks/audit-filter-backups.md` · Engram mirror: pending (optional) · Branch: `feat/audit-filter-backups` (from `feat/webhook-log-audit`)

## Objective
Two small ops improvements: (T1) filter the staff audit trail by `resultCode` now that V33 made the refusal codes fine-grained; (T2) give the backup job an image that has openssl so encrypted dumps can be written and verified, keeping the fail-closed behavior of T39d.

## Constraints
- No migration (V34 is the next free number; ask before adding one). No commits (the user has not granted commit permission for this work), no push, no merge.
- Never touch the user's stack on 5433/8080; local verification uses throwaway containers only.
- Artifacts in English. RED before GREEN where a runnable test exists.

## Route
Delegated writer (fork of the parent session); trigger: 2+ non-trivial files per task.

## Tasks
- [x] T1 `resultCode` filter on `GET /api/v1/admin/ops/audit` (validated against `AuditResult`, 400 on unknown, AND-combined with the other filters), tests, OpenAPI and HANDOFF.
- [x] T2 Backup image with openssl, compose change, encrypted restore-verify path, docs, local throwaway verification.

## Acceptance
- T1: default and postgres suites green; unknown value is a 400 problem response; old (`STATE_NOT_ALLOWED`) and V33 codes are both filterable.
- T2: fail-closed refusal still holds without key/flag; encrypted dump is written and restore-verify prints PASS against a throwaway postgres; docs describe build, env vars, key handling and restore.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/ops/AdminAuditController.java
- src/main/java/com/kodicia/billing/ops/AdminAuditQueries.java
- src/main/java/com/kodicia/billing/ops/AdminAuditService.java
- src/test/java/com/kodicia/billing/**
- ops/backup/**
- docker-compose.backup.yml
- odd/HANDOFF.md
- odd/tasks/audit-filter-backups.md

## Progress / evidence
T1 (tier medium): RED = `OutboxOpsApiTest` 2 failures (unknown `resultCode` answered 200; the filter was ignored). GREEN = `OutboxOpsApiTest` + `OpsApiDocsTest` pass; default `./mvnw -B test`: 2876 tests, 0 failures, 1 skipped; postgres `-Dgroups=postgres -DexcludedGroups=`: 1140 tests, 0 failures on the rerun (first run: 1 failure in `PgTenantPortalHttpTest.theListIsPagedFilteredAndScopedToTheTokensTenant`, an unrelated flake: it asserts a body does not contain `b-1` and a random UUID in the body contained `4b-1972`). Changes: `AdminAuditController` (param `resultCode`, typed `AuditResult`, so an unknown value is a 400 like `action`; empty value counts as absent like the other filters), `AdminAuditQueries.Filter` (+ `a.result = :resultCode`), tests in `OutboxOpsApiTest`, param list in `OpsApiDocsTest`, HANDOFF. No migration. Index: not added; the filter scans `admin_audit_log` like the existing `action` filter does (no index on either); worth an index on (result_code, occurred_at) only if the trail grows large: ask before adding V34.
T2: `ops/backup/Dockerfile` (postgres:16-alpine + openssl), `docker-compose.backup.yml` (both services use `kodicia-billing-backup:16` with a build section), comments in the two scripts, HANDOFF ops docs (build, env, key handling, restore). Scripts unchanged in behavior: the encrypted restore path already existed and now has openssl. Verified with throwaway containers (network/volume/db `kodicia-bktest-*`, removed afterwards; the user's stack and the e2e containers untouched): image built, `openssl version` 3.5.9; no key/no flag exit 1 and nothing written; key on plain image exit 1; key on the new image writes `.dump.enc` (`Salted__` header) + manifest `encrypted=yes`; restore-verify with the right key PASS (counts 7 and 42 match), wrong key / no key / plain image / tampered file each FAIL exit 1. `sh -n` OK on both scripts; `shellcheck` reports only info-level SC2317/SC2015 and SC1097 on `IFS==` (valid POSIX, all pre-existing, unchanged lines); `docker compose config -q` OK with dummy values.
Not run: `docker compose ... up/run` of the overlay against a base stack (it needs the app network; the user's stack must not be touched and the e2e stack belongs to devKo1), so the compose build path was validated by `config -q` plus a manual `docker build` of the same context. Uncommitted by instruction.
