# Feature: webhook-log-audit

Locator: `odd/tasks/webhook-log-audit.md` · Engram topic: `odd/webhook-log-audit/tasks` (mirror pending)

## Objective
Give `REFUND_WEBHOOK` jobs the same support tooling the transaction webhooks have (delivery log, attempt view, audited redelivery), and give `admin_audit_log` finer refusal result codes. Worktree `kodicia-billing-obs`, branch `feat/webhook-log-audit` (from main 38bc35e). This feature owns migrations V32 and V33.

## Constraints
- Do not touch the tenant portal (`/api/v1/tenant/**`), the merchant API refund endpoints or the existing admin refund endpoints.
- No push, no merge: the orchestrator verifies and merges. One work-unit commit per task, conventional messages, no attribution.
- Artifacts in English. Real RED first where a runnable test exists.

## Tasks
- [x] T1 Refund webhook delivery log + staff views + audited redelivery (V32). Route: delegated writer; trigger: 2+ non-trivial files.
- [x] T2 Finer audit refusal codes in `admin_audit_log` (V33), without breaking existing rows or the support playbook. Route: delegated writer.

## T1 design decision: separate table, not an extension of `webhook_deliveries`
`webhook_deliveries` (V24) has `transaction_id BIGINT NOT NULL` with a FK to `transactions`, and a CHECK on `event_type` limited to `transaction.*`. Reusing it for refund events would mean: dropping and recreating constraints on a live table (valid on H2 and PostgreSQL alike), turning the single FK into a polymorphic nullable pair (`transaction_id` / `refund_id`) with an exactly-one-of CHECK, and touching the T38a code, views and tests that rely on `transaction_id` being non-null. A separate table `refund_webhook_deliveries` keeps both logs strongly constrained (real FK to `refunds`, `ON DELETE CASCADE`, event type CHECK `refund.completed|refund.failed`), leaves V24 and its code untouched, and costs only a small amount of mirrored code. It reuses `DeliveryOutcome` (same CHECK list) and the same retention property and clean-up.

T1 semantics kept from T38b: at most 5 accepted redeliveries per refund in any 24 hours (counted from the job payload, same constants), 409 while the job is PENDING/PROCESSING or when nothing can be redelivered, 409 on a lost optimistic-lock race, the SAME event id with new timestamp and signature, and the unsigned `Kodicia-Redelivery: true` header whenever the log already holds an earlier attempt of the refund (the previous `job.getAttempts() > 0` hint was always false after a redelivery reset, which zeroes the attempts).

Audit: `WEBHOOK_REDELIVER` with the new target type `REFUND` (enum only; no CHECK on `target_type` since V30). Refusal result codes reused the existing ones in T1; T2 refines them (see below).

## T2 design: drop the result list CHECK, the enum is the single list
`admin_audit_log.result_code` had `ck_admin_audit_log_result_code` (six values, V25), so every new reason needed a migration and several distinct reasons shared `STATE_NOT_ALLOWED`. V33 drops that CHECK and does not replace it (the V30 precedent for `action` and `target_type`): `AuditResult` is the single list, with tests that every code fits `VARCHAR(30)` and inserts, and the column stays `NOT NULL`. Alternative rejected: re-adding a longer list (the next feature would need V34 again; the enum already guards the application writer, and the table has no other writer).
Old rows are untouched and keep their meaning; the six old codes are still valid and still written where no finer code applies. New codes replace `STATE_NOT_ALLOWED` only where it hid a distinct reason: outbox retry/cancel `JOB_DONE`, `JOB_PROCESSING`, `JOB_SKIPPED`; redelivery (transaction and refund) `NO_WEBHOOK_JOB`, `JOB_SKIPPED`, and for a refund `REFUND_NOT_FINAL`; refused refund requests one code per refusal (`TRANSACTION_NOT_APPROVED`, `CAPABILITY_UNAVAILABLE`, `PARTIAL_NOT_SUPPORTED`, `WINDOW_CLOSED`, `AMOUNT_EXCEEDS_REFUNDABLE`, same names as `RefundRefusedException.Refusal`). HTTP 409 texts do not change: the finer codes map to the sentence of the generic code they refine (the refund request 409 text always came from the refusal itself). The audit API still lists any code as a string enum; only its description grew.

## Allowed edit surfaces
- src/main/resources/db/migration/V32__refund_webhook_deliveries.sql
- src/main/java/com/kodicia/billing/transactions/webhook/**
- src/main/java/com/kodicia/billing/ops/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/observability/**
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md
- odd/tasks/webhook-log-audit.md

## Progress / evidence
T1 done (delegated writer; risk tier HIGH-ish: migration, audit, permissions). Commit: see `git log` (message `feat(ops): log and redeliver refund webhooks (V32)`).

- RED: tests written first; `./mvnw -B test-compile` failed with "cannot find symbol" for `RefundWebhookDelivery`, `RefundWebhookDeliveryRepository`, `RefundDeliveryAttempt`, `RefundWebhookDeliveryLogService`.
- GREEN: default profile `./mvnw -B test`: 2869 tests, 0 failures, 0 errors, 1 skipped (BUILD SUCCESS). Postgres profile `./mvnw -B test -Dgroups=postgres -DexcludedGroups=`: 1137 tests, 0 failures (BUILD SUCCESS).
- New tests: `ops/RefundWebhookDeliveriesV32{Migration,H2}Test` (+ `postgres/PgRefundWebhookDeliveriesV32MigrationTest`), `transactions/RefundWebhookDeliveryLogTest` (10), `transactions/AdminRefundWebhookApiTest` (12), base `RefundWebhookCommittedSupport`, Pg subclasses of the two Spring tests.
- Why the new Spring tests are NOT transactional: the log row is written in its own REQUIRES_NEW transaction, which cannot see a refund that only exists in an uncommitted test transaction (the FK fails and the failure is swallowed by design). They commit and clean up, like the other `*Committed*` tests.
- Existing tests changed: `RefundWebhookTest.aFailedAttemptIsRetried...` (the `Kodicia-Redelivery` hint now follows the log, covered in `RefundWebhookDeliveryLogTest`), `WebhooksApiDocsTest` (the refund webhook paths are allowed in the admin group), `PgSchemaTest` (31 migrations, versions end `30, 32`: V31 belongs to another line, expect a trivial merge conflict there).
- Main files: `V32__refund_webhook_deliveries.sql`; `transactions/webhook/{RefundWebhookDelivery, RefundWebhookDeliveryRepository, RefundWebhookDeliveryLog, RefundWebhookDeliveryLogService, RefundDeliveryAttempt}`; `RefundWebhookJobHandler` (logs, log-driven redelivery hint); `WebhookDeliveryCleanup` (purges both tables); `ops/{AdminRefundWebhookController, RefundWebhookRedeliveryService, RefundWebhookAttemptsResponse, RefundWebhookRedeliveryResponse}`; `AuditTargetType.REFUND`; `OpsConflictException.refundRedeliveryRefused`; OpenAPI wording; `odd/HANDOFF.md`.
- Open: no merchant (API key) or tenant-portal view/redelivery of refund webhooks (other developers' areas); no e2e scenario; refusal codes are the existing ones (T2).

T2 done (delegated writer; risk tier HIGH-ish: migration and audit). Commit: see `git log` (message `feat(ops): finer audit refusal codes (V33)`).

- RED: `./mvnw -B test-compile` failed with "cannot find symbol" (`AuditResult.JOB_DONE`, `NO_WEBHOOK_JOB`, `forRefundRefusal`, ...) after the existing tests were changed to expect the finer codes and the new tests were written.
- GREEN: default `./mvnw -B test`: 2875 tests, 0 failures, 0 errors, 1 skipped. Postgres `./mvnw -B test -Dgroups=postgres -DexcludedGroups=`: 1139 tests, 0 failures. (A first default run failed on `MetricsFlowsTest` which still expected `STATE_NOT_ALLOWED` for a cancel of a canceled job; now `JOB_SKIPPED`.)
- New tests: `ops/AdminAuditResultV33MigrationTest` (+ `AdminAuditResultV33H2Test`, `postgres/PgAdminAuditResultV33MigrationTest`: V30 rows survive, a finer code is refused before V33 and inserts after, NOT NULL and length kept, no list CHECK left), `ops/AuditResultTest`.
- Existing tests changed (expected codes only; every HTTP status and 409 text assertion is unchanged): `OutboxOpsApiTest`, `WebhookRedeliveryApiTest` (+ a no-job case), `AdminRefundWebhookApiTest` (not-final and no-job cases), `AdminRefundApiTest`, `AdminRefundCommittedTest`, `MetricsFlowsTest`, `PgSchemaTest` (32 migrations, ending `30, 32, 33`).
- Main files: `V33__admin_audit_result_codes.sql`, `ops/{AuditResult, OutboxOpsService, WebhookRedeliveryService, RefundWebhookRedeliveryService, OpsConflictException, AdminRefundService, AuditEntryResponse}`; `odd/HANDOFF.md` (refusal code table in the support playbook).
- Open: rows written before V33 keep `STATE_NOT_ALLOWED` (not rewritten on purpose); the audit endpoint has no `resultCode` filter; tenant-portal refund requests (devKo1) must pick `AuditResult.forRefundRefusal` if they ever audit.

## Next step
Orchestrator: independent verification, merge (V31 from devKo1 lands between V30 and V32; update `PgSchemaTest` list to include 31 then).
