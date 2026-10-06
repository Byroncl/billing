# Feature: api-docs-scalar

Locator: `odd/tasks/api-docs-scalar.md` · Engram topic: `odd/api-docs-scalar/tasks` (mirror pending: Engram session registration fails)

## Objective
Interactive API documentation rendered with Scalar, generated from the code (OpenAPI 3) so it never drifts. Requested by the user. Three audiences, three documents: Admin API (internal dashboard), Merchant API (tenants' backends, the one customers read), Widget API (checkout token surface).

## Research (verified 2026-10-06, not yet built against this project)
- springdoc-openapi v3 is the line that supports Spring Boot 4 (README of springdoc/springdoc-openapi). Latest on Maven Central: `org.springdoc:springdoc-openapi-starter-webmvc-api:3.1.1`. Use the `-api` starter (no bundled Swagger UI), since Scalar replaces the viewer.
- Scalar's official Spring Boot integration: `com.scalar.maven:scalar-webmvc` (latest on Maven Central 0.6.78), configured with `scalar.enabled=true` and `scalar.sources[n].url|title|slug|isDefault` (docs: scalar documentation/docs-for/spring-boot.md). springdoc keeps generating the document (default `/v3/api-docs`, groups at `/v3/api-docs/{group}`).
- UNVERIFIED until built: that springdoc 3.1.1 and scalar-webmvc 0.6.78 work with Spring Boot 4.1.1 in this project, the exact Scalar UI path, and the exact property keys. The writer must verify against the real build and the libraries' docs (context7 is available) and record the real values in the evidence. If scalar-webmvc does not work, the fallback is a static HTML page in `src/main/resources/static/` loading `https://cdn.jsdelivr.net/npm/@scalar/api-reference` and calling `Scalar.createApiReference('#app', { sources: ... })` pointing at the springdoc JSON endpoints (document this deviation).

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Real RED first where meaningful (tests for the documents). Artifacts and documentation text in English. Do not commit.
- Run this AFTER outbox-charges (T12): the pay response semantics change there, and this task touches every controller (annotations), so nobody else may be writing in the tree.
- Only `pom.xml` changes: the two new dependencies (versions pinned explicitly). No other dependency changes.
- Never expose secrets in examples: use obvious placeholders (`kod_xxxxxxxx...`).

## Design
- Three springdoc groups (`GroupedOpenApi`): `admin` (`/api/v1/tenants/**`, `/api/v1/gateways/**`; i.e. everything that is neither merchant nor checkout), `merchant` (`/api/v1/merchant/**`), `widget` (`/api/v1/checkout/**`). Each appears as its own Scalar source/tab; `merchant` is the default.
- Security schemes declared in OpenAPI: `ApiKeyAuth` (apiKey in header `X-API-Key`) applied to the merchant group; `CheckoutToken` (apiKey in header `X-Checkout-Token`) applied to the widget group; admin group documented as currently unauthenticated with a note that dashboard login is coming.
- Each controller gets `@Tag` (name + short description) and each operation a one-line `@Operation(summary)`; query params and request bodies are described where the DTO validation alone is not self-explanatory (limits, scopes wire values like `users:read`, `metadata` JSON object <= 4 KB, amounts in USD with 2 decimals, `expiresInSeconds` range). Keep the annotation text short and factual.
- A global `OpenApiCustomizer` adds the shared RFC 7807 `ProblemDetail` error responses (400, 401, 403, 404, 409, 410, 422 where they can occur) so each operation lists only the codes it really returns; do not blanket-add every code to every operation.
- API info block: title "Kodicia Billing API", description (payment gateway provider, Ecuador, USD only), version from the project version, plus the explanation of the checkout-session flow (merchant creates session with the secret key, widget pays with the one-time token) in the merchant group description.
- Examples: request/response examples for `POST /api/v1/merchant/checkout-sessions` and the widget `pay`; the `token` field is documented as "returned only once".
- Exposure control: docs are enabled by default for development and switchable per environment through one env var: `springdoc.api-docs.enabled=${DOCS_ENABLED:true}` and `scalar.enabled=${DOCS_ENABLED:true}` (or the verified equivalents). The merchant/widget auth filters must NOT block the docs paths (they only cover their own prefixes today; keep it that way and test it). Document in the feature file that production should set `DOCS_ENABLED=false` for the admin group or put it behind auth once dashboard login exists.

## Tasks
- [x] T14 API docs with Scalar: pom dependencies, 3 groups, security schemes, tags/summaries on all controllers, error-response customizer, examples, env switch, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree (baseline: suite after T12).
- Tests prove: each group's `/v3/api-docs/{group}` returns valid OpenAPI 3 JSON; every public path of the three prefixes appears in exactly its group; the two security schemes are present and applied to the right group only; the create-session `token` field is documented only in the create response schema (not in the read schema); no schema exposes `keyHash`, `tokenHash`, `credentials`, `passwordHash` or numeric internal ids; docs paths are reachable without `X-API-Key`/`X-Checkout-Token`; the Scalar page is served (HTTP 200, HTML) at the verified path; with `DOCS_ENABLED=false` the docs endpoints are not served.
- Evidence includes the real versions and property keys used, and a short note on any deviation from this spec.

## Allowed edit surfaces
- pom.xml
- src/main/java/com/kodicia/billing/**/controller/*.java (annotations only: @Tag, @Operation, @Parameter, @Schema; no behavior changes)
- src/main/java/com/kodicia/billing/**/dto/*.java (annotations only: @Schema descriptions/examples; no behavior changes)
- src/main/java/com/kodicia/billing/docs/**
- src/main/resources/application.properties
- src/main/resources/static/** (only for the static-page fallback)
- src/test/resources/application.properties
- src/test/java/com/kodicia/billing/docs/**
- odd/tasks/api-docs-scalar.md

## Progress / evidence
T14 done (delegated writer; not committed by the writer).
- RED: tests written first (`src/test/java/com/kodicia/billing/docs/ApiDocsTest.java`, `ApiDocsDisabledTest.java`), run before any main change: 10 failures in ApiDocsTest (every `/v3/api-docs/{group}` and `/scalar` returned 404); the 2 DOCS_ENABLED=false tests passed trivially at that point (404 anyway) and became meaningful once the enabled test passed.
- GREEN: full `./mvnw -B test` = 767 tests, 0 failures (755 baseline + 12 new), BUILD SUCCESS.
- Resolved versions (pom properties `springdoc.version`, `scalar.version`): `org.springdoc:springdoc-openapi-starter-webmvc-api:3.1.1`, `com.scalar.maven:scalar-webmvc:0.6.78` (pulls `scalar-core:0.6.78`). Both resolve and run on Spring Boot 4.1.1.
- OpenAPI JSON: `/v3/api-docs/admin`, `/v3/api-docs/merchant`, `/v3/api-docs/widget` (also `/v3/api-docs`). Scalar UI: `/scalar` (JS at `/scalar/scalar.js`), sources switch between merchant (default), widget, admin.
- Property keys (observed working): `springdoc.api-docs.enabled=${DOCS_ENABLED:true}`, `springdoc.swagger-ui.enabled=false`, `scalar.enabled=${DOCS_ENABLED:true}`, `scalar.path=/scalar`, `scalar.sources[n].url|title|slug|isDefault`, plus `kodicia.docs.version=@project.version@` (Maven-filtered, feeds info.version).
- DOCS_ENABLED=false: `/v3/api-docs`, `/v3/api-docs/{group}` and `/scalar` all return 404 (tested). Production should set it to false (admin group has no auth yet).
- Fallback NOT used (static page), but DEVIATION: scalar-webmvc's `ScalarWebMvcAutoConfiguration` is not discovered by Boot 4.1.1 from its `AutoConfiguration.imports` (absent from the condition report), so `docs/ScalarConfig.java` imports it explicitly with `@Import`; it remains conditional on `scalar.enabled`.
- Note: `src/test/resources/application.properties` shadows the main one on the classpath, so the docs/scalar keys are repeated there (without `springdoc.swagger-ui`/version).
- Files: pom.xml (2 deps + 2 version properties); `docs/OpenApiConfig.java` (3 `GroupedOpenApi`, info, security schemes `ApiKeyAuth` X-API-Key on merchant, `CheckoutToken` X-Checkout-Token on widget, admin documented as unauthenticated), `docs/ProblemResponsesCustomizer.java` (ProblemDetail schema + per-operation 400/401/403/404/409/410/422 derived by group/method/path), `docs/ScalarConfig.java`; `@Tag` + `@Operation(summary)` on the 11 controllers; `@Schema` descriptions/examples on CreateCheckoutSessionRequest, CreatedCheckoutSessionResponse (token "returned only once", placeholder `cst_EXAMPLE...`) and PaymentResponse; both application.properties; the two test classes.
- Not done: `@Parameter` descriptions on list query params and per-operation examples beyond the DTO-level ones; error codes are rule-derived, not verified per operation against every use case.

## Next step
Dashboard authentication, then protect or disable the admin docs in production; the widget project last (the widget's own docs can reuse the `widget` group).
