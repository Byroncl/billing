# Dev-only end-to-end harness

Runs the REAL application (built from the repository `Dockerfile`) against a FAKE Payphone, and drives the whole payment
flow with the widget core (`../kodicia-widget/src/core.js`). Nothing here is part of the production image
(`dev-tools` and `docker-compose.e2e.yml` are in `.dockerignore`), nothing calls the real Payphone, and every secret is
throwaway.

## What is where

| Path | Purpose |
|---|---|
| `docker-compose.e2e.yml` (repository ROOT, not in this folder) | Compose project `kodicia-e2e`: `db`, `payphone-fake`, `app` on network `kodicia-e2e-net`, volume `kodicia-e2e-pgdata`. |
| `dev-tools/e2e/FakePayphone.java` | The fake Payphone (JDK only, run by the `payphone-fake` container with `java FakePayphone.java`). |
| `up.sh`, `seed.sh`, `run-e2e.sh`, `demo.sh`, `down.sh` | The sequence (see below). |
| `seed-real.sh` | For YOU only: seeds your own stack against the real Payphone. The harness never runs it. |
| `driver.mjs`, `jsonx.mjs`, `lib.sh` | The scenario driver (node), a tiny JSON helper (no `jq` needed) and shared shell helpers. |
| `scenario10-support-tools.sh`, `scenario11-refunds.sh`, `scenario12-roles-permissions.sh`, `scenario13-tenant-portal.sh`, `scenario14-tenant-refunds.sh`, `scenario15-tenant-session.sh`, `scenario16-tenant-users.sh` | The seven bash and curl scenarios run by `run-e2e.sh` after the driver. |
| `.env.e2e`, `.session.json`, `.demo.pid` | Generated, mode 600, git-ignored, deleted by `down.sh`. |

Ports, all on `127.0.0.1` only: database `5434`, application `8082`, fake Payphone `8090`, demo page `8099`.
Container names: `kodicia-e2e-db`, `kodicia-e2e-app`, `kodicia-e2e-payphone-fake`. The application image is tagged
`kodicia-e2e-app:local` (your `kodicia-billing-app:local` is never touched). Your own stack (`kodicia-billing`, ports
5433/8080) is not used or affected.

## Sequence

```
bash dev-tools/e2e/up.sh        # check ports, generate .env.e2e, build, start, wait until healthy
bash dev-tools/e2e/seed.sh      # tenant, settings, API key, PAYPHONE gateway (fake credentials), .session.json
bash dev-tools/e2e/run-e2e.sh   # 16 scenarios (1 to 9 node, 10 to 16 bash), PASS/FAIL per line, exit code 1 on any FAIL (about 4 min; recreates the app container once)
bash dev-tools/e2e/demo.sh      # optional: serve the widget demo page and print api-base, public key and a fresh token
bash dev-tools/e2e/down.sh      # stop the demo, remove containers, network, volume and generated files
```

Every script can be run from any directory. Every compose call is `docker compose -p kodicia-e2e -f docker-compose.e2e.yml
--env-file dev-tools/e2e/.env.e2e ...`: the `--env-file` is mandatory so the repository's real `.env` is never read.
If you run compose by hand, always pass it (and never run `docker compose config` without `-q`, it prints resolved values).

### What each script does

- `up.sh`: checks with `ss` that 5434, 8082 and 8090 are free (8099 only warns), generates `.env.e2e` with `openssl rand`
  (database password, `GATEWAY_CREDENTIALS_KEY`, `JWT_SECRET`, platform admin `admin@e2e.test` plus a random password),
  builds the image, starts the stack and waits (bounded) for the three healthchecks. It prints no value.
- `seed.sh`: through the real admin API (curl to `127.0.0.1:8082`): platform login, tenant, settings (`allowedOrigins`
  `http://localhost:8099`, webhook URL `https://127.0.0.1:9/e2e-webhook` and a webhook secret), API key with scopes
  `transactions:create` and `transactions:read`, catalog gateway `PAYPHONE`, enabled for the tenant with the obviously
  fake credentials `{"token":"e2e-token","storeId":"e2e-store"}`. Writes `.session.json` (secret key, public key,
  tenant id, api base). The webhook URL exists only so the `WEBHOOK` outbox job is created at final status: the
  application's SSRF guard blocks loopback addresses, so nothing is ever sent.
- `run-e2e.sh`: runs `driver.mjs --phase 1` (scenarios 1 to 8 plus the baseline step of scenario 9), then `switch_to_second_key`
  (in `lib.sh`: appends a freshly generated second key and the active id `k1` to `.env.e2e`, never printed, and recreates ONLY the
  app container with `docker compose ... up -d --no-deps app`, then waits for it to be healthy), then `driver.mjs --phase 2`
  (scenario 9). The exit code is non-zero when either phase has a FAIL. NOTE: the application container is RECREATED in the
  middle of the run (same name, new container; the database and the fake keep running).
- `demo.sh`: starts the JDK's `jwebserver` on `127.0.0.1:8099` serving the widget project (`WIDGET_DIR`, default
  `../kodicia-widget`), creates one fresh checkout session and prints ONLY the demo URL, api-base, public key and the
  one-time token to paste into the page. Run it again for another token. Against the fake, open the payment URL that the
  widget shows only to see it is `https://payp.page.link/e2e-...`, which does not resolve: to "pay", approve it in the
  fake with `curl -X POST http://127.0.0.1:8090/fake/approve/<ref>` (list refs with `GET /fake/links`) or cancel with
  `/fake/cancel/<ref>`.
- `down.sh`: stops the demo server (by PID file, only if it is really a `jwebserver`), `docker compose ... down -v`,
  deletes the generated files, then verifies that no container, network or volume named `kodicia-e2e*` remains. The built
  image `kodicia-e2e-app:local` (and the pulled base images) are left; it tells you how to remove the image.

## The scenarios (`driver.mjs`)

The driver uses the widget core with a real HTTP client (Node's `http` module, because a browser-like `Origin: http://localhost:8099`
header must be sent) and a stub window.

1. Happy path: create a session with the secret key, the widget core opens the (stub) window, pays, receives a
   `payp.page.link` URL, the fake approves after 3 s, the core reaches APPROVED by polling; the merchant API shows the
   transaction APPROVED and the timeline `CREATED > LINK_CREATED > APPROVED`; a `WEBHOOK` outbox job exists for it (read-only
   `psql` count inside the `db` container, joined through `transactions.public_id`); the fake received the tenant's
   `storeId`.
2. Cancel path: ends CANCELED (widget, merchant API and timeline).
3. Wrong public key, a garbage token and a missing public key give the same generic 401 (identical bodies); a foreign
   `Origin` gives 403 without `Access-Control-Allow-Origin`; the allowed origin gets 200 and its own origin echoed.
4. Queue path: a burst of five pays on five fresh sessions. The e2e stack gives one link slot every 5 s, so four or five
   widgets show `queued` with a shrinking `queue.position`, then `awaiting` (link ready), then APPROVED.
5. Idempotent create-session replay: same `Idempotency-Key` and body twice returns the same token with
   `Idempotent-Replayed: true`; a different body answers 422.
6. CORS preflight: `OPTIONS` with the allowed origin answers 204 with `Access-Control-Allow-Origin` and
   `X-Public-Key` in `Access-Control-Allow-Headers`. Note: a preflight carries no token, so the backend cannot know the
   tenant: ANY well-formed origin is echoed (only a malformed one, such as `null`, gets no CORS headers). The real origin
   check is the 403 of the actual request (scenario 3).
7. EXTRA, notification hint: rotates the notification key through the admin API, posts a forged Payphone-style
   notification to the public endpoint, and checks the event `PROVIDER_NOTIFIED` and that the payment is APPROVED a moment
   later without anyone polling `/result`. The compose file sets `KODICIA_PUBLIC_BASE_URL=https://e2e.invalid` only so the
   admin view shows the notification URL (the host is never called, the driver posts to `127.0.0.1`).

8. EXTRA, login lockout and a real 429 (T36b). Last on purpose: it empties the per-IP login limiter. It creates a dedicated
   throwaway platform user through the admin API (`lock-test-<random>@e2e.test`, random strong password generated in the
   driver and never printed), so the harness admin is never locked: the lockout is per (email, remote address) pair. It
   checks that (a) five wrong-password logins answer the same generic 401 (identical bodies and headers); (b) the sixth,
   with the CORRECT password, is still that same 401 byte for byte (the pair is locked, which is never revealed); (c)
   further logins end in a real `429` from the per-IP login limiter (20 per minute) with `application/problem+json`, the
   fixed detail "Too many requests. Please retry later.", a numeric `Retry-After` of at least 1 and no email or address in the
   body. The lock lives in the `login_attempts` table of the throwaway database, which `down.sh` wipes with the volume
   (rows would expire by themselves anyway); the throwaway user is deactivated at the end.

   Re-running `run-e2e.sh` right after a run: the per-IP login budget (20 per minute, shared by every login from this
   machine because the application sees one address) may still be empty, so the driver's own admin login (scenarios 7 and 8)
   waits the `Retry-After` seconds of a `429` (capped at 70 s) and retries ONCE. Scenario 8 has a longer time limit for that.

9. EXTRA, encryption key rotation (T37b). It needs the application restarted with a second key, so it is split in two phases. It runs in
   two phases around the switch made by `run-e2e.sh` (see above). Phase 1 only checks the baseline (printed as a note, no PASS
   line of its own): `GET /api/v1/admin/crypto/status` shows the keyring `[k0]` with `k0` active and the three encrypted columns
   (`tenant_gateways.credentials_encrypted`, `tenant_settings.webhook_secret_encrypted`, `idempotency_keys.token_encrypted`)
   holding only `k0`/`legacy` values. Phase 2, against the recreated application, is the scenario's PASS line: (b) the status
   shows `[k0, k1]` with `k1` active and the old rows still under `k0`; (c) `POST .../reencrypt?dryRun=true` completes and the
   counts are unchanged (nothing written); (d) `POST .../reencrypt` completes (the driver polls the status with its own bounded
   timers), every old count is 0, nothing failed, and `retirableKeyIds` contains `k0`; a new start answers `422` (nothing
   pending) and cancel without a run `409`; (e) a payment with the RE-ENCRYPTED gateway credentials is APPROVED and the fake
   recorded the storeId (the fake refuses a link request without a Bearer token); (f) the `WEBHOOK` job of that transaction has
   the recorded reason `BLOCKED_ADDRESS` (the loopback URL, nothing is sent) and not `SECRET_UNAVAILABLE`: the handler decrypts
   the signing secret BEFORE it checks the destination address, so reaching the address check proves the re-encrypted secret
   was decrypted. No key, ciphertext or plaintext is printed (the status shows ids and counts only).

   Re-running `run-e2e.sh` on a stack that was already rotated: the env file already names the second key, so nothing is
   changed or restarted, scenario 9 finds nothing pending (the expected `422`), and still pays and checks the webhook.

10. EXTRA, support tools (T38b), `scenario10-support-tools.sh` (bash and curl only, run by `run-e2e.sh` last, after scenario 9; it creates
   its own two tenants, keys and a paid transaction through the real API, and reads the platform admin login from the env file;
   the admin login waits once for the per-IP limiter that scenario 8 may have emptied). One payment is approved through the
   fake; the tenant's webhook URL (`https://127.0.0.1:9/e2e-webhook`) is blocked by the SSRF guard, so the delivery log records
   `BLOCKED_ADDRESS` attempts. It checks: the admin and merchant delivery views (fixed fields, no URL, no secret, one event id,
   consecutive `attemptNo`); isolation (another tenant's key: 404 on both calls), scopes (a key without `webhooks:write`: 403),
   credentials (no key or token: 401, an API key on the admin path: 401); a redelivery while the job is PENDING is a 409 with the
   fixed sentence; the job is then ended DEAD by the real worker; merchant redelivery (202), admin retry, admin redelivery, up to
   five accepted redeliveries in total and the sixth refused with the fixed limit sentence (merchant and admin); the audit trail
   holds the staff actions only (2 accepted and 2 refused redeliveries for the transaction plus the retry), never the merchant's.
   ONE database write is a test aid: `UPDATE outbox_jobs SET attempts = max_attempts - 1, next_attempt_at = now()` on the
   transaction's PENDING webhook job (through `docker compose exec db psql`), so the worker makes the last attempt and ends the job
   DEAD in seconds instead of after about 32 hours of real backoff. The `Kodicia-Redelivery` header cannot be seen here (the
   request is blocked before it is sent): it is covered by `WebhookRedeliveryCommittedTest` and `WebhookJobHandlerTest`.
   To point the script at another throwaway stack set `E2E_PROJECT`, `E2E_COMPOSE_FILE`, `E2E_ENV_FILE`, `E2E_APP_PORT` and
   `E2E_FAKE_PORT` (the defaults are this harness).

11. EXTRA, refunds (T35a), `scenario11-refunds.sh` (bash and curl only, run by `run-e2e.sh` after scenario 10; it creates its own
   two tenants, three keys (one with `refunds:write` and `refunds:read`, one "old" key with every scope that existed before refunds,
   one for the other tenant) and two paid transactions). It checks: a partial refund is refused (409: the Payphone adapter only
   reverses the whole payment); the full refund answers 202 `REQUESTED`, the `REFUND` job calls the fake's
   `POST /api/Reverse/Client` and the refund becomes `COMPLETED` while the transaction stays `APPROVED` with `refundedAmount` and
   `refundableAmount`; the replay with the same `Idempotency-Key` answers the same refund with `Idempotent-Replayed: true`, the
   same key with another body is 422, a second refund is 409 (nothing left); the timeline shows `REFUND_REQUESTED` and
   `REFUND_COMPLETED`; a refund of a sale the fake then cancels ends `FAILED` with `PROVIDER_REJECTED` and gives its amount back;
   the old key is 403 on write and read, another tenant's key is 404, a malformed body or key is 400/422; the limits report shows the
   refunded amount, a net used amount and the monthly count NOT given back; the admin outbox view lists the `REFUND` job and the
   `REFUND_WEBHOOK` job under their transaction and tenant (through the refund) and the webhook job records `BLOCKED_ADDRESS`
   (the SSRF guard blocks the tenant's loopback URL, so the signed delivery itself is not observable here). Not exercised live:
   a closed window (the fake does not simulate the Payphone same-day-until-20:00 cutoff and the stack has no controllable clock; the
   committed tests cover it with a hand-driven clock). Run after 19:55 Ecuador time the window is really closed: the scenario then
   only checks that refusal (409) and says so. The Payphone reversal is UNVERIFIED against the real service; the fake follows only the
   public documentation (`POST /api/Reverse/Client`, success is the bare JSON `true`, failures are `{message, errorCode}`).
   Staff flow (T35b, same script, section 9b): it creates SUPPORT and FINANCE platform users and checks, on `/api/v1/admin/**`, the
   SUPER_ADMIN refund (202, `PLATFORM_USER`, tenant fields, replay, `COMPLETED`, admin `refundedAmount`, second 409), SUPPORT and
   READ_ONLY (read 200, write 403 `refunds:write`), FINANCE refund, tenant API keys refused, the list filters and the
   `REFUND_REQUEST` audit trail (refusal `AMOUNT_EXCEEDS_REFUNDABLE`, no row for the replay, actor by public id and name).
12. EXTRA, roles and permissions (T40b2), `scenario12-roles-permissions.sh` (bash and curl only, run by `run-e2e.sh` last, after scenario 10;
   after scenario 11). It logs in as the harness admin with a bounded retry on `429` (honouring `Retry-After`, capped at 70 s, six
   attempts, because scenario 8 may have emptied the per-IP login bucket) and creates its OWN users and roles with a unique name
   per run through the real admin API, so it can run again on a used stack: (a) a `SUPPORT` platform user created with `roleIds`
   (the id comes from `GET /api/v1/admin/roles?scope=PLATFORM`) logs in, gets `200` on `GET /api/v1/admin/ops/outbox/summary` and
   `403` with `requiredPermission` = `tenants:write` on `POST /api/v1/tenants`; (b) the admin assigns `READ_ONLY` only (the ops read
   still works, a write is `403`), then `FINANCE` (the ops read is `403` with `ops:read`, transactions are readable): every change takes
   effect on the NEXT request with the SAME token; (c) the harness admin is the only active `SUPER_ADMIN`, so a dedicated OPERATOR (a
   custom role with `platform-users:read|write`, NOT a SUPER_ADMIN) and the admin itself try to demote it (`PUT .../roles`, also with
   `[]`), deactivate it and block it: every attempt is `409` with the fixed text; if a build ever answered `200` the operator restores
   the admin at once and the scenario fails; with a second `SUPER_ADMIN` the demotion of one succeeds, a `SUPER_ADMIN` may deactivate
   ITSELF, and the remaining one is protected again; (d) a `TENANT` role with a `PLATFORM` permission, a `PLATFORM` role with a
   `TENANT`-only permission and a `TENANT` role given to a platform user are `422` and change nothing; the single `DELETE` of the
   API (`204`) removes an unassigned custom role, and a system role or an assigned role is `409`. It also checks the audit trail
   (`ROLE_CREATE`, `ROLE_ASSIGN`, `ROLE_UNASSIGN`, `ROLE_DELETE` rows, no names or permission codes in them) and a user created without
   `roleIds` gets `READ_ONLY` (`[]` means no role). There is no failing login in this scenario, so no lockout can touch the admin.
   At the end every user it created is deactivated and its operator role deleted (inactive users never count as `SUPER_ADMIN` holders;
   leftovers of a failed run, active users named `e2e-roles-*`, are deactivated at the start of the next run).
13. EXTRA, tenant portal (T40c), `scenario13-tenant-portal.sh` (bash and curl only, run by `run-e2e.sh` last, after scenario 12). Same login
   retry on `429` as scenario 12 (platform login for the admin, `POST /api/v1/auth/tenant/login` for the tenant users), and it needs
   the fake Payphone (it makes one payment per tenant through the widget flow, not approved: the portal shows any status). It creates
   TWO tenants (A and B, each with a PAYPHONE gateway, a key and its allowed origin) and three tenant users with unique names:
   A's user created WITHOUT `roleIds` (so it gets the default `VIEWER`), B's user, and a user of A created with `roleIds: []`.
   (a) `GET /api/v1/tenant/me` answers `200` with the user, the tenant (public id and name), `roles: ["VIEWER"]` and the effective
   permissions (`transactions:read`, `reports:read`, no write); a user with NO role gets `200` with empty roles and permissions.
   (b) A's user lists its own transactions, reads the detail and the events timeline, and the summary report.
   (c) Isolation both ways: B's user gets `404` (the body of a missing id, compared after masking the id) for A's transaction detail and
   events, B's list contains only B's payment and A's list never B's, and a `tenantPublicId` in the query changes nothing.
   (d) Permissions are read on every request: in the portal v0 every TENANT system role holds `transactions:read` and `reports:read`,
   so no system role lacks a portal permission; the scenario therefore makes a CUSTOM `TENANT` role of tenant A that holds only
   `reports:read` (admin role API), gives it to A's user with `PUT /api/v1/tenants/{t}/users/{u}/roles` and shows, with the SAME token, `403`
   with `requiredPermission` = `transactions:read` on the list, detail and events while the summary and `/me` stay `200` (`/me` then
   lists exactly that role and `reports:read`); giving `VIEWER` back applies on the very next request; the no-role user gets `403`
   with its code everywhere except `/me`. (e) A platform token on `/api/v1/tenant/me` is `403` ("requires a tenant access token", no
   `requiredPermission`) and a tenant token on `/api/v1/tenants`, `/gateways`, `/platform-users` and `/admin/ops/audit` is `403`; no
   token, a malformed token, a token with a forged signature and a non-Bearer scheme are the same generic `401` (same body). (f)
   Deactivating the user through the admin API makes the SAME token `401` at once, and activating it brings it back. (g) No portal body
   carries a numeric internal id, a password hash, a gateway credential or a tenant id field. At the end the users are deactivated and
   the custom role is deleted; the tenants stay (like every other scenario). There is no failing login, so no lockout can trigger.

### E2E rate limits (T36a/T36b) in the stack

The e2e application runs with the limiter ON and its DEFAULT limits (nothing is relaxed in `docker-compose.e2e.yml`, see the
tuning section), so the scenarios also prove that a normal flow (the burst of five pays of scenario 4 and its polling, the
repeated admin logins) is not limited by the defaults. The application sees every request from the Docker bridge address
(one address for the whole harness), which is the worst case for the per-IP buckets.

### E2E tuning (in `docker-compose.e2e.yml`)

`KODICIA_GATEWAYS_PAYPHONE_LINKS_PER_MINUTE=12` (one link slot every 5 s, so a burst queues visibly and drains in about 25 s),
`KODICIA_GATEWAYS_PAYPHONE_BASE_URL=http://payphone-fake:8090`, `KODICIA_GATEWAYS_PAYPHONE_LINK_HOSTS=payp.page.link`,
`DOCS_ENABLED=false`, `KODICIA_PUBLIC_BASE_URL=https://e2e.invalid`. `status-per-minute` (25) and `max-queue-wait` (120 s) stay at
their defaults. The `app` container receives only the variables listed in the file (there is no `env_file`).

### The fake Payphone

`POST /api/Links` (Bearer required, validates the amounts in cents, `currency`, `clientTransactionId` at most 15 characters,
`storeId`, `reference` at most 100, `expireIn`; answers the JSON string `"https://payp.page.link/e2e-<ref>"`; a duplicate
reference answers 400 with `{message, errorCode, errors[]}`), `GET /api/Sale/client/{ref}` (404 before the link, then
`statusCode` 1 pending, 3 approved, 2 canceled), `POST /api/Reverse/Client` (T35a: Bearer required, body `{clientId}`; reverses an
approved sale once and answers the bare `true`, otherwise 400 `{message, errorCode}`; UNVERIFIED against the real service, no
same-day window). Control: `POST /fake/approve/{ref}`, `/fake/cancel/{ref}`, `/fake/pending/{ref}`,
`/fake/reset`, `GET /fake/links` (refs, status and whether it was reversed, no tokens). Flags: `--port N`, `--rate N` (429 beyond N calls per minute, counted
separately for links and status queries; add it to the `command` in the compose file to try it). It never logs the Bearer token
or any body.

## What is NOT verified

- The real Payphone: whether `Sale/client` answers for a payment made through a link, what it returns before the customer
  pays, the real error shapes, rate limits and the external notification. The fake only mirrors what the adapter parses.
- The browser DOM layer of the widget (rendering, focus, popup behavior): the driver uses the DOM-free core with a stub window.
  Check the demo page manually in a browser.
- A real TLS webhook delivery (the SSRF guard blocks the loopback URL on purpose).

## Run it against REAL Payphone

For YOU, with your own credentials. Nothing in this harness ever runs it.

1. Rebuild and restart your own stack to the CURRENT code first (`docker compose up -d --build`, your `kodicia-billing`
   project). Flyway will apply migrations V14 to V23 to your database: V14 admin report indexes, V15 public key of the API keys,
   V16 Payphone link columns (short client reference, payment link), V17 idempotency scoped per API key, V18 transaction
   statuses and the events table, V19 gateway capabilities, V20 link queue and status budget state, V21 gateway notification
   key, V22 login attempts (the durable login lockout), V23 the encryption key rotation run table. Back up the database first if it holds data you care about. `kodicia.public-base-url` is NOT needed for this test; the
   real notification URL (register it in the Payphone portal) is a separate optional step described in `odd/HANDOFF.md`
   ("Payphone external notification (T29)").
2. Make sure a platform admin exists (the `PLATFORM_ADMIN_EMAIL` / `PLATFORM_ADMIN_PASSWORD` bootstrap, see `odd/HANDOFF.md`).
3. Export the values in YOUR shell (never put them in a file of this repository; the script never reads a `.env`):

   ```
   export TOKEN_PAYPHONE=...        STORE_ID_PAYPHONE=...
   export ADMIN_EMAIL=...           ADMIN_PASSWORD=...
   export API_BASE=http://127.0.0.1:8080
   bash dev-tools/e2e/seed-real.sh
   ```

   It fails with a message naming any missing variable (never a value). It creates a tenant with a unique suffix, sets
   `allowedOrigins` to `http://localhost:8099`, creates an API key, creates the `PAYPHONE` catalog gateway if missing
   (a 409 is tolerated), enables it with your credentials, writes `.session.json` and creates one session of `DEMO_AMOUNT`
   (default `0.01` USD). It prints the api-base, public key and one-time token.
4. `bash dev-tools/e2e/demo.sh` (use `DEMO_AMOUNT=0.01` to keep it a 1-cent payment) serves the page and prints a fresh
   token each time. Open `http://localhost:8099/demo/index.html`, paste api-base, public key and token, press Pay, complete
   the 1-cent payment in the Payphone window (or cancel it) and watch the result.
5. Afterwards stop the demo server with `bash dev-tools/e2e/down.sh` (it only removes the `kodicia-e2e` project, which does not exist
   in this case, plus the generated files and the demo server) and review the transaction timeline through the merchant API.

## Safety notes

- All e2e secrets are random and throwaway, created by `up.sh` into `.env.e2e` (mode 600, git-ignored) and deleted by `down.sh`.
  The only credentials in committed files are the obviously fake `e2e-token` / `e2e-store`.
- Never use your real `.env` with the e2e compose file; always keep `--env-file dev-tools/e2e/.env.e2e`.
- `seed-real.sh` puts your Payphone token into the real application's encrypted store only; it is not written to any file here.
  `.session.json` after `seed-real.sh` holds that tenant's API secret key (mode 600, git-ignored): delete it when done.
- The fake container mounts only `FakePayphone.java`, read-only; the generated files never enter a container.

## Troubleshooting

- A port is busy: `up.sh` names it. Is a previous run still up? `bash dev-tools/e2e/down.sh`. Otherwise free the port.
- The first build is slow: the Dockerfile downloads the Maven dependencies inside the build. Later builds are cached.
- Application logs: `docker logs kodicia-e2e-app` (they contain no secrets by design); fake logs: `docker logs kodicia-e2e-payphone-fake`
  (method, path, status only).
- `up.sh` says a container is `unhealthy`: read the last log lines it prints. A common cause is a stale `.env.e2e` with an old
  database volume: run `down.sh`, then `up.sh`.
- A scenario fails: run it again; if it still fails, read `docker logs kodicia-e2e-app` and `GET http://127.0.0.1:8090/fake/links`.
- `jwebserver` not found: set `JAVA_HOME` to a JDK 18+ (the script also looks in `~/.local/jdk/jdk-21*`).
