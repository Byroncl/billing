# Feature: gateway-decoupling

Locator: `odd/tasks/gateway-decoupling.md` · Engram topic: `odd/gateway-decoupling/tasks` (mirror pending: Engram saves fail from the writer sessions)

## Objective
Payphone is implemented as an adapter behind `PaymentGatewayAdapter`, selected by `code()` through `PaymentGatewayRegistry`, so other providers can be plugged in. Requested by the user ("asi se podrian adaptar diferentes proveedores"). An audit found Payphone knowledge leaking into shared code, which would force every future provider to edit shared files. T31 removes those leaks with NO behavior change, and proves it with a second, fake provider.

## Leaks found (2026-10-07, `rg -i payphone --glob '!transactions/payphone/**'` over src/main)
1. `transactions/usecase/GetCheckoutResult` depends on `transactions.payphone.PayphoneProperties` (the on-demand check interval).
2. `transactions/service/PaymentService` imports `transactions.payphone.ClientRefs` (short client reference generator, Payphone's 15-char limit).
3. `gateways/service/GatewayCredentialsValidator` has a hardcoded `if ("PAYPHONE".equalsIgnoreCase(gatewayCode))` branch.
4. `transactions/service/TransactionsConfig` enables `PayphoneProperties` directly.
5. (Next feature) the planned rate-limit queue (`odd/tasks/payphone-queue.md`) assumes Payphone's numbers; the limits must come from the adapter.
Text-only mentions in docs/schemas (example values, descriptions "for example Payphone") are fine.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group. Real RED first (see Acceptance for what RED means here). Artifacts in English. Do not stage or commit (the orchestrator commits).
- NO behavior change for Payphone or any other flow: every existing test must pass with at most import/constructor wiring changes, no assertion changed. No new migration, no pom change, no property renamed.
- Never open or print the user's real `.env`, never call the real Payphone, do not run the live smoke test, do not touch containers (the `kodicia-billing-*` compose stack belongs to the user).
- Dependency direction stays: `transactions` may depend on `gateways`, never the reverse; `payphone` package may depend on `transactions.adapter` and `gateways`, and nothing outside `payphone` may import it.

## Design
- Credentials rule port in the gateways module: `gateways/service/GatewayCredentialsRule` (`String gatewayCode()`, `void validate(Map<String,Object> credentials)` throwing the existing `InvalidGatewayCredentialsException` with a fixed detail that never contains values). `GatewayCredentialsValidator` collects all `GatewayCredentialsRule` beans by upper-cased code (duplicate code = startup failure, like the registry) and applies the matching one; no rule for a code keeps today's behavior (any JSON object). Move the Payphone check into a `PayphoneCredentialsRule` bean inside the payphone package (same messages, same 400 mapping, same tests).
- Generic client reference: move the generator out of the payphone package into `transactions/adapter` (for example `ClientReferences`) parameterized by length and alphabet. `PaymentGatewayAdapter` gains `default int clientReferenceLength()` returning 0 (meaning: no short reference needed); PayphoneGatewayAdapter returns 15. `PaymentService` asks the adapter instead of importing Payphone classes. Keep the same uniqueness retry behavior and column.
- Adapter-declared limits: new record `GatewayRateLimits(int linksPerMinute, int statusQueriesPerMinute, Duration onDemandCheckInterval)` in `transactions/adapter`; `PaymentGatewayAdapter` gains `default GatewayRateLimits rateLimits()` returning an "unlimited" value (0 = unlimited for the two counters, a sensible default interval of 3 s). Payphone implements it from its existing properties (`on-demand-interval` today; the two per-minute counters read new properties `links-per-minute` and `status-per-minute` with default 25 and are NOT enforced yet: enforcement is T28). `GetCheckoutResult` uses `adapter.rateLimits().onDemandCheckInterval()` instead of `PayphoneProperties`.
- Self-contained provider package: add `PayphoneConfig` (a `@Configuration` in the payphone package that enables `PayphoneProperties` and declares the API client/adapter beans if they are not component-scanned), and remove the Payphone reference from `TransactionsConfig`.
- Contract test for "a new provider is a drop-in": a test-only second LINK adapter (code `ACMEPAY`, `clientReferenceLength()` 12, its own `GatewayCredentialsRule` requiring a `apiKey`, its own `GatewayRateLimits`) registered next to Payphone in a test configuration, plus a flow test showing: enabling the gateway validates ITS credentials (and Payphone's rule does not apply to it), a payment produces an `action`, the VERIFY job resolves it through the shared code, the client reference has length 12, and nothing outside the test configuration was edited. If any shared class needs a change to support it, that is a leak: fix the leak, not the test.
- Architecture guard test (plain JUnit, no new dependency): walk `src/main/java` and assert (a) no file outside `com/kodicia/billing/transactions/payphone/` imports `com.kodicia.billing.transactions.payphone`, and (b) no Java source outside that package contains the string literal `"PAYPHONE"` in code (comments, `@Schema` example strings and docs text are allowed: scan only for `equalsIgnoreCase("PAYPHONE")`/`.equals("PAYPHONE")`/`"PAYPHONE".` patterns, and document the rule the test enforces).

## Tasks
- [x] T31 Gateway decoupling: credentials rule port, generic client reference, adapter-declared limits, self-contained Payphone config, second-provider contract test, architecture guard (route: delegated writer session dev-k; trigger: 2+ non-trivial files; evidence below)

## Acceptance
- Default suite and postgres group green in the REAL tree, with ZERO assertion changes in existing tests (list every existing test file touched and why: only imports/constructor wiring are acceptable).
- RED: write the contract test and the architecture guard first; they must fail on the current tree for the right reasons (the guard flags the three imports/literals above; the second provider cannot be enabled or cannot resolve its reference length without editing shared code), then go green.
- Evidence lists before/after of the `rg -i payphone --glob '!transactions/payphone/**'` output.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/gateways/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/resources/application.properties (only the two new Payphone per-minute properties)
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md (one short paragraph: how to add a provider)
- odd/tasks/gateway-decoupling.md

## Progress / evidence
T31 done (not staged or committed; the orchestrator commits).

RED (observed before any main-code change for the guard; compile-level for the rest):
- `ProviderIsolationArchitectureTest` alone: 4 run, 2 behavioural failures for the right reasons. Imports/FQN of the payphone package flagged in `PaymentService`, `TransactionsConfig`, `GetCheckoutResult`; the hardcoded code flagged in `gateways/service/GatewayCredentialsValidator`. The other 2 tests (scanner sees the tree, comment-vs-code detector) passed.
- Contract test, `ClientReferencesTest`, `PayphoneDeclarationsTest`: compile-level RED only (`GatewayRateLimits`, `ClientReferences`, `clientReferenceLength()`, `rateLimits()` did not exist). Honest note: the gateways-side main change (`GatewayCredentialsRule`, validator as a bean) was written before `GatewayCredentialsValidatorTest`, so that test has no separate RED.

GREEN: `./mvnw -B test` = 1374 tests, 0 failures, 0 errors, 1 skipped (`PayphoneLiveSmokeTest`, opt-in guard; baseline 1350 + 24 new). Postgres group `-Dgroups=postgres -DexcludedGroups=` = 443 green, no fork death. Testcontainers cleaned up; the user's compose containers untouched.

BEFORE `rg -i payphone --glob '!**/transactions/payphone/**' src/main` (19 lines): V16 migration comment; 6 application.properties lines (comments + 4 properties); `ByGatewayResponse` @Schema example; `GatewayCredentialsValidator` `"PAYPHONE".equalsIgnoreCase`; `PaymentService` import `ClientRefs`; `CreateCheckoutSessionRequest` @Schema example; `PaymentResponse` @Schema text; `TransactionsConfig` `PayphoneProperties.class`; `GetCheckoutResult` import, field and constructor parameter `PayphoneProperties` (3 lines); `CheckoutWidgetController` 2 doc strings; `CheckoutResultResponse` @Schema text.

AFTER (16 lines, all text or configuration, no Java import or code branch): V16 migration comment (frozen, text); application.properties: the 2 original comment lines, `base-url`, `link-ttl-hours`, `on-demand-interval`, `link-hosts` (property names are the Payphone contract, unchanged) plus the NEW comment line and `links-per-minute`, `status-per-minute`; `ByGatewayResponse`, `CreateCheckoutSessionRequest` @Schema examples; `PaymentResponse`, `CheckoutResultResponse` @Schema descriptions; `CheckoutWidgetController` 2 doc strings. Removed: the validator branch, the `ClientRefs` import, the `PayphoneProperties` import/field/parameter and the `TransactionsConfig` reference.

Files (main): new `gateways/service/GatewayCredentialsRule`, `transactions/adapter/ClientReferences`, `transactions/adapter/GatewayRateLimits`, `transactions/payphone/PayphoneCredentialsRule`, `transactions/payphone/PayphoneConfig`. Modified `GatewayCredentialsValidator` (now a @Component collecting rules; duplicate code = IllegalStateException at startup), `InvalidGatewayCredentialsException` (generic 1-arg message plus 2-arg `(code, requirement)`; the Payphone message is byte-identical), `CreateTenantGateway`, `ReplaceTenantGatewayCredentials` (inject the validator), `PaymentGatewayAdapter` (`clientReferenceLength()`, `rateLimits()`, `MAX_CLIENT_REFERENCE_LENGTH`=15, `DEFAULT_CLIENT_REFERENCE_LENGTH`=14), `PaymentService`, `GetCheckoutResult`, `TransactionsConfig`, `PayphoneGatewayAdapter`, `PayphoneProperties` (+2 fields, 4-arg constructor kept, `@ConstructorBinding` on the canonical one), `ClientRefs` (thin wrapper over `ClientReferences`, keeps LENGTH=14), `application.properties` (only the 2 new properties + comment), `odd/HANDOFF.md` (one paragraph).
New tests: `ProviderIsolationArchitectureTest`, `GatewayCredentialsValidatorTest`, `transactions/adapter/ClientReferencesTest`, `transactions/payphone/PayphoneDeclarationsTest`, `transactions/AcmePayProvider` (test-only adapter, rule, limits, @TestConfiguration), `transactions/SecondProviderContractTest` (6 tests).

Existing test files touched (wiring only, no assertion expression changed): `gateways/PayphoneCredentialsTest` (the 3 validator tests call the injected `validator.validate(...)` instead of the old static `GatewayCredentialsValidator.validate(...)`; the added `@Autowired validator` field); `gateways/usecase/TenantGatewayUseCasesTest` (constructor wiring: `new CreateTenantGateway(service, NO_RULES)` and `new ReplaceTenantGatewayCredentials(service, NO_RULES)`, plus the `NO_RULES` constant and import). `PayphoneGatewayAdapterTest`, `PayphoneLiveSmokeTest`, `FakeLinkAdapter` and all `new PayphoneProperties(...)` call sites are untouched (compatibility constructor and `ClientRefs` wrapper).

Semantics: `clientReferenceLength()` is the EXACT length of the generated reference (Payphone returns 14, the stored length today; ACMEPAY 12), at most 15 (column `VARCHAR(15)`, no new migration). `GetCheckoutResult` resolves the adapter first and throttles with `adapter.rateLimits().onDemandCheckInterval()`; a gateway without an adapter uses the 3 s default; a non-LINK adapter still claims the check and then returns without calling the gateway, as before.

Deviations: (1) `clientReferenceLength()` returns 14 for Payphone, not 15, because it is an exact length, not a maximum. (2) A LINK adapter declaring 0 gets the default length 14 instead of no reference (a LINK transaction is located through its reference; without it the VERIFY flow would never settle, and the untouched `FakeLinkAdapter` declares nothing). Length 0 on SERVER_CHARGE means no reference, as today. (3) The reference column bounds any provider to at most 15 characters until a migration widens it. (4) `GetCheckoutResult` now loads the gateway before the throttle claim (one extra read per poll that used to be skipped when throttled).

## Next step
T30 finer statuses and history; then T28 queue (uses `rateLimits()`), T29 notification endpoint.
