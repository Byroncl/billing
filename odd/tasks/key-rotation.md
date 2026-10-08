# Feature: key-rotation

Locator: `odd/tasks/key-rotation.md` · Engram topic: `odd/key-rotation/tasks`

## Objective
Today ONE key (`GATEWAY_CREDENTIALS_KEY`, AES-256-GCM) encrypts every stored secret, so changing it makes all of them unreadable. Requested by the user ("implementala y luego me lo comentas porque no entiendo del todo"): make the key replaceable WITHOUT losing data. Each ciphertext records which key version produced it, the application can hold several keys at once, one is ACTIVE for new writes, and a safe, resumable, observable procedure re-encrypts everything under the new key so the old one can be retired.

## What is encrypted today (verified in code; the writer must re-verify with rg and list every use)
`gateways/service/CredentialsCipher` is used by: tenant gateway credentials (`tenant_gateways.credentials_encrypted`), tenant webhook secrets (`tenant_settings.webhook_secret_encrypted`, VARCHAR(500)), idempotency replay tokens (`idempotency_keys.token_encrypted`, VARCHAR(512), live at most 24 h), and the decrypt paths in `ChargeJobHandler`, `WebhookJobHandler`, `LinkInitiator`/verifier code. Current format: base64(IV[12] || ciphertext || 16-byte tag), no version marker.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group run separately. Real RED first (typed tests written and RUN red before implementing). Artifacts in English. Do not stage or commit.
- No new dependencies. Never open the user's real `.env`, never print a key or plaintext, do not touch containers outside the e2e project, no downloads or installs.
- BACKWARD COMPATIBLE: with only `GATEWAY_CREDENTIALS_KEY` set (today's deployment), behavior and stored data are unchanged and readable, and the application starts exactly as before.
- Next free migration version if needed (for the rotation run record).

## Design
- Ciphertext format v2: `<keyId>.<base64(IV||ciphertext||tag)>` where `keyId` matches `[a-z0-9]{1,8}`. A value WITHOUT the `<keyId>.` prefix is LEGACY and is decrypted with the key whose id is the fixed legacy id `k0`. Prefix detection must be unambiguous (base64 standard alphabet contains no `.`).
- Keyring configuration: `GATEWAY_CREDENTIALS_KEY` keeps working and defines key `k0`. Optional additional keys through one property `kodicia.crypto.keys` (env `KODICIA_CRYPTO_KEYS`) formatted `id:base64,id:base64` and the active key id through `kodicia.crypto.active-key-id` (env `KODICIA_CRYPTO_ACTIVE_KEY_ID`, default `k0`). Validation at startup (fail with a fixed message that never echoes key material): every key base64, exactly 32 bytes; ids match the pattern and are unique; `k0` is reserved for `GATEWAY_CREDENTIALS_KEY`; the active id exists. New writes always use the ACTIVE key and the v2 format (so with the default configuration new writes become `k0.<...>`, still decryptable by this code; document that an older build cannot read v2).
- `CredentialsCipher` becomes the single place for this (keyring lookup by id, encrypt with active, decrypt with the id found). A ciphertext whose key id is not in the keyring fails with a fixed `UnknownKeyIdException` (no leak of ids beyond the id itself, which is not secret) mapped wherever decryption happens exactly like today's undecryptable-secret handling (job RETRY with a fixed reason `SECRET_UNAVAILABLE`, 500-free API behavior).
- Registry of encrypted columns: an `EncryptedColumn` abstraction (table, id column, ciphertext column, version/optimistic-lock handling, batch read/write) with one implementation per column above, registered as beans. A guard test fails if any production class calls `CredentialsCipher.encrypt` for a column that is not registered (scan sources like the T31 architecture guard) so a future encrypted column cannot be forgotten.
- Re-encryption: an outbox job type `REENCRYPT` processes one registered column at a time in batches (default 200 rows, ordered by id, resumable by last processed id stored in a run record), for rows whose ciphertext is not under the active key id (legacy or old key). For each row: decrypt, re-encrypt with the active key, VERIFY by decrypting the new value and comparing in memory, then update the row with an optimistic version check (a concurrent change by a normal request, such as a rotated webhook secret, wins and the row is skipped and retried later); never log or persist plaintext; failures are counted per row with fixed codes (`UNKNOWN_KEY`, `CORRUPT`, `CONFLICT`), a row that fails permanently is left untouched and reported. The job is idempotent, safe to run twice or concurrently on two instances (row-level optimistic locking plus `FOR UPDATE SKIP LOCKED` batch claim), and stops cleanly on database outages (existing resilience rules).
- Operation endpoints (platform token, `/api/v1/admin/crypto/**`, already under the protected `/api/v1/admin` prefix): `GET /api/v1/admin/crypto/status` returns the configured key ids (ids only, never material), the active id, and for each registered column the COUNT of rows per key id (including `legacy` and `unknown`), plus the last run's progress and failure counts; `POST /api/v1/admin/crypto/reencrypt` starts a run (optional `dryRun=true` that only counts and decrypt-verifies without writing; optional `batchSize` within bounds), refusing with 409 while a run is active and 422 if the active key id is already the only one in use and nothing is pending; `POST /api/v1/admin/crypto/reencrypt/cancel` stops after the current batch. Record runs in a small `crypto_rotation_runs` table (id, started/finished, status, per-column processed/skipped/failed counts as columns or JSON, no secrets). Document all of it in the Scalar admin group.
- Retirement rule enforced by the status output: a key may be removed from the keyring only when its count is 0 in every column; the HANDOFF runbook explains it step by step (generate a new key with `openssl rand -base64 32`; add it as `KODICIA_CRYPTO_KEYS=k1:<new>`; set `KODICIA_CRYPTO_ACTIVE_KEY_ID=k1`; restart; call status; call reencrypt (optionally dryRun first); watch status until old counts reach 0; remove the old key from the configuration and restart; keep the old key backed up until you are sure). Include a rollback section.
- Out of scope (mention in HANDOFF): rotating `JWT_SECRET` (a restart invalidates sessions; tokens last 60 minutes), per-tenant keys, KMS/Vault integration (the keyring is the seam where it would plug in).

## Tasks
- [ ] T37 Encryption key rotation: v2 ciphertext format with legacy compatibility, keyring config and validation, registered encrypted columns with guard, REENCRYPT job with verify-before-write, status/reencrypt/cancel endpoints, run table, docs and runbook, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree. Tests prove: legacy (unprefixed) ciphertext decrypts with `k0` and with only `GATEWAY_CREDENTIALS_KEY` configured the whole application behaves as before (all existing tests untouched and green); new writes carry the active key id; multi-key keyring decrypts old and new; unknown key id gives the fixed error and a job RETRY, never a leak; startup validation cases (bad base64, wrong length, duplicate ids, reserved id, missing active id) fail with fixed messages without echoing material; the guard catches an unregistered encrypted column; re-encryption end to end for every registered column on H2 and PostgreSQL (rows move to the new key id, plaintext round-trips identically, webhook signature and a gateway call still work afterwards); verify-before-write catches a deliberately corrupted ciphertext; concurrent normal update vs re-encryption (optimistic conflict, no lost update, no plaintext overwritten by stale data); two instances running the job concurrently never double-process a row (real threads on PostgreSQL); resumable after an interruption (simulate a crash mid-run); dryRun writes nothing; 409/422/cancel behavior; status counts exact; no key material or plaintext in logs, responses, events, job payloads or run records (scan with sentinel secrets); docs list the new admin paths.
- The E2E harness still passes (run the dev-tools/e2e sequence with the e2e project only) and gets one new scenario: configure a second key, activate it, reencrypt, then pay successfully with the re-encrypted gateway credentials and a webhook signature check.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/crypto/** (new package; move or wrap CredentialsCipher access as designed)
- src/main/java/com/kodicia/billing/gateways/**
- src/main/java/com/kodicia/billing/configurations/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- src/main/resources/application.properties
- src/test/resources/application.properties
- the next free migration under src/main/resources/db/migration/
- src/test/java/com/kodicia/billing/**
- dev-tools/e2e/** and docker-compose.e2e.yml (the new scenario only)
- odd/HANDOFF.md
- odd/tasks/key-rotation.md

## Progress / evidence
(pending)

## Next step
T38 support tools, T39 observability, T40 roles and permissions (permission `crypto:rotate` for these endpoints), T35 refunds.
