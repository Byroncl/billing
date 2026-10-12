package com.kodicia.billing.docs;

import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import com.kodicia.billing.auth.TenantAuthenticationFilter;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * One OpenAPI document per audience: admin (internal dashboard), auth (login), merchant (tenant backends), widget
 * (checkout) and webhooks (the public endpoints payment providers call).
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

	static final String API_KEY_AUTH = "ApiKeyAuth";
	static final String CHECKOUT_TOKEN = "CheckoutToken";
	static final String PUBLIC_KEY = "PublicKey";
	static final String BEARER_AUTH = "BearerAuth";

	private static final String TITLE = "Kodicia Billing API";
	private static final String INTRO = "Payment gateway provider for Ecuador. All amounts are in USD with 2 decimals. "
			+ "Errors are RFC 7807 problem documents (`application/problem+json`).";

	private final String version;

	OpenApiConfig(@Value("${kodicia.docs.version:0.0.0-dev}") String version) {
		this.version = version;
	}

	/** One document for the protected admin API; its paths come from the single list the protection filter uses. */
	@Bean
	GroupedOpenApi adminApi() {
		return group("admin", "Admin API",
				"Internal API for the dashboard: tenants, gateways, users, API keys, settings, limits and platform "
						+ "users. Every endpoint requires `Authorization: Bearer <accessToken>` with a **platform** "
						+ "token (log in at `POST /api/v1/auth/platform/login`); a tenant token is refused with 403. "
						+ "Tokens are short-lived; deactivating or blocking a platform user cuts it off immediately.\n\n"
							+ "**Permissions:** every operation also needs a permission (`resource:action`, for example `tenants:write`) "
							+ "granted through the roles of the platform user; the code is shown on each operation (extension "
							+ "`x-required-permission`, generated from the code, and in its description). A user whose roles do not "
							+ "grant it gets `403` with the fixed detail `The required permission is missing.` and the property "
							+ "`requiredPermission`. Roles are read on every request (no cache), so a role change applies to the next "
							+ "call with the same token. An endpoint that has no permission mapped is denied by default.\n\n"
							+ "**Roles:** permissions are grouped in roles. The system roles (`SUPER_ADMIN`, `SUPPORT`, `FINANCE`, `READ_ONLY` for "
							+ "staff; `OWNER`, `ADMIN`, `FINANCE`, `VIEWER` for tenants) come from the application and can never be changed "
							+ "or deleted through the API; custom roles are managed under `/api/v1/admin/roles` and given to users with "
							+ "`PUT /api/v1/platform-users/{publicId}/roles` and "
							+ "`PUT /api/v1/tenants/{tenantPublicId}/users/{userPublicId}/roles`. A new platform user gets `READ_ONLY` and a "
							+ "new tenant user `VIEWER` unless `roleIds` says otherwise. The last ACTIVE (active and not blocked) holder of "
							+ "`SUPER_ADMIN` can never lose the role, be deactivated or be blocked (409). Every role and assignment change "
							+ "is audited. The API has no deletion at all except one: `DELETE /api/v1/admin/roles/{publicId}`, which removes "
							+ "a custom role nobody holds.",
				PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream().map(prefix -> prefix + "/**")
						.toArray(String[]::new),
				schemes(BEARER_AUTH,
						new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
								.description("Short-lived platform access token returned by `POST /api/v1/auth/platform/login`.")));
	}

	/** The tenant portal (tenant users' own view); its path comes from the one constant the authentication filter uses. */
	@Bean
	GroupedOpenApi tenantApi() {
		return group("tenant", "Tenant API",
				"The tenant portal: what a tenant's own users see of their tenant. Every endpoint requires "
						+ "`Authorization: Bearer <accessToken>` with a **tenant** token (log in at `POST /api/v1/auth/tenant/login`); a "
						+ "platform token is refused with 403, and so is a tenant token on the Admin API. Tokens are short-lived; the user "
						+ "AND its tenant are checked on every request, so deactivating or blocking either cuts the user off immediately "
						+ "(the same generic 401 as a bad token). Every endpoint is scoped to the tenant of the token: there is no tenant "
						+ "parameter anywhere, and another tenant's resource is a 404.\n\n"
						+ "**Permissions:** every operation either needs a TENANT permission (`resource:action`, for example "
						+ "`transactions:read`) granted through the roles of the tenant user, or is explicitly **authenticated only** "
						+ "(`GET /api/v1/tenant/me`). The code is shown on each operation (extension `x-required-permission`, generated "
						+ "from the code, and in its description); an authenticated-only operation carries `x-authenticated-only`. A user "
						+ "whose roles do not grant the code gets `403` with the fixed detail `The required permission is missing.` and "
						+ "the property `requiredPermission`. Roles are read on every request (no cache), so a role change applies to the "
						+ "next call with the same token. An endpoint that declares neither is denied by default.\n\n"
						+ "**System roles** (assigned by Kodicia staff, or by `roleIds` when a user is created; a new user gets `VIEWER`): "
						+ "`OWNER` (every tenant permission), `ADMIN` (everything except `roles:write`), `FINANCE` (transactions, reports "
						+ "and refunds) and `VIEWER` (every `:read`). All four can read the transactions, their refunds and the summary "
						+ "report; requesting a refund (`refunds:write`) is for `OWNER`, `ADMIN` and `FINANCE`.",
				new String[] { TenantAuthenticationFilter.PREFIX + "/**" },
				schemes(BEARER_AUTH,
						new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
								.description("Short-lived tenant access token returned by `POST /api/v1/auth/tenant/login`.")));
	}

	/** Public: the login endpoints that hand out the bearer tokens. */
	@Bean
	GroupedOpenApi authApi() {
		return group("auth", "Auth API",
				"Login endpoints (public, no token needed). A successful login returns a short-lived bearer token. "
						+ "Platform tokens open the Admin API; tenant tokens open the Tenant API (the tenant portal).",
				new String[] { "/api/v1/auth/**" }, Map.of());
	}

	/** Public: the endpoints payment providers call (not merchants, not customers, not the dashboard). */
	@Bean
	GroupedOpenApi webhooksApi() {
		return group("webhooks", "Webhooks API",
				"Endpoints that payment providers call to notify us. They are **public and unauthenticated by the providers' own design** "
						+ "(no token, header or signature exists), so everything they send is a **hint**, never trusted and never applied as is: the "
						+ "backend only uses it to check that payment now, asking the provider itself with the tenant's own credentials. They are not "
						+ "part of the merchant, widget or admin APIs and need no key or token. The URL of each tenant gateway, with its random key, is "
						+ "shown by the Admin API (`notificationUrl`) once `kodicia.public-base-url` is configured; the user registers it in the "
						+ "provider's portal. Polling stays as the fallback: notifications are not guaranteed.",
				new String[] { "/api/v1/webhooks/**" }, Map.of());
	}

	@Bean
	GroupedOpenApi merchantApi() {
		return group("merchant", "Merchant API",
				"For tenants' backends. Authenticate with the secret key in the `X-API-Key` header.\n\n"
						+ "**Key pair:** every API key has a secret key (`kod_...`, shown only once when the key is created; keep it on "
						+ "your server) and a paired public key (`kod_pk_...`, readable any time from the admin API). The public key "
						+ "is NOT a secret: it is meant for the browser, where anyone can read it. The protection of the widget is the "
						+ "one-time session token, your allowed origins and the secret key that is needed to create sessions. What the "
						+ "public key adds is identification: the widget must send it in `X-Public-Key`, it must belong to the key "
						+ "that created the session, and deactivating or expiring a key kills its in-flight sessions. The public key "
						+ "can be rotated without touching the secret.\n\n"
						+ "**Checkout flow:** your backend creates a checkout session with the secret key and receives a one-time "
						+ "`token` (returned only once). The session remembers which API key created it. `Idempotency-Key` is scoped per API key: only "
						+ "a retry by the same key replays the original session, and another key of your tenant using the same string "
						+ "creates its own. Your frontend hands the token and your public key to the widget, which pays the session with "
						+ "the `X-Checkout-Token` and `X-Public-Key` headers (see the Widget API). Afterwards read the session or its "
						+ "transaction with this API.\n\n"
						+ "**Gateways and capabilities:** `GET /api/v1/merchant/gateways` (scope `gateways:read`) lists your gateways with "
						+ "their `effectiveCapabilities`: what each gateway can do for your tenant (link payment, status query, bank catalog, "
						+ "reversal, ... with limits, currencies and amount range), already reduced by anything disabled for your account. "
						+ "Use it to adapt your checkout; the widget gets the same information as a few booleans (`features`).\n\n"
						+ "**Transaction statuses:** `PENDING` (created, being processed with the provider), `QUEUED` (waiting for a slot "
						+ "to create the payment link), `AWAITING_PAYMENT` (payment link ready, waiting for the customer: it does not mean "
						+ "the customer is paying) and the final statuses `APPROVED`, `DECLINED` (rejected by the bank or gateway), "
						+ "`CANCELED` (canceled by the customer or the provider), `EXPIRED` (the payment link expired unpaid) and `FAILED` "
						+ "(technical error, including a payment link that could not be created or was never created before its deadline). `PENDING`, `QUEUED` and `AWAITING_PAYMENT` are in-flight: they count against the monthly "
						+ "limits together with `APPROVED`, while a canceled, expired, declined or failed payment frees its quota. A final "
						+ "status never changes. In the reports `pending` is every in-flight status, `canceled` and `expired` have their own "
						+ "buckets and the `approvalRate` is approved / (approved + declined + failed). Some providers cannot tell a "
						+ "customer cancellation from a bank rejection: their rejected payments are reported as `CANCELED`.\n\n"
						+ "**Webhooks:** when a transaction reaches a final status your webhook receives exactly one signed event: "
						+ "`transaction.approved`, `transaction.declined`, `transaction.canceled`, `transaction.expired` or "
						+ "`transaction.failed`. In-flight statuses emit nothing. `data.status` carries the status. A refund that reaches a final status "
						+ "sends one more signed event, with the same signature scheme and headers (including a `Kodicia-Event-Id` that stays the "
						+ "same on every attempt): `refund.completed` or `refund.failed`, whose `data` holds only `refundId`, `transactionId`, "
						+ "`amount`, `currency`, `status` and `failureCode` (null unless the refund failed). Refund webhooks are not listed in the "
						+ "merchant webhook delivery views and cannot be redelivered by a merchant (platform staff can).\n\n"
						+ "**Refunds:** `POST /api/v1/merchant/transactions/{publicId}/refunds` (scope `refunds:write`) asks the gateway to "
						+ "give money back for an `APPROVED` transaction; the refund is `REQUESTED`, then `COMPLETED` or `FAILED`. The "
						+ "transaction keeps its status and shows `refundedAmount` and `refundableAmount`. What a gateway allows is part of its "
						+ "capabilities: some only reverse the whole payment, and some only on the day of the payment. Read refunds with "
						+ "`refunds:read`. Scopes `refunds:write` and `refunds:read` are never granted to existing keys. A COMPLETED refund gives "
						+ "its amount back to the monthly amount limit (shown as `refunded` in the limits report) but not to the monthly "
						+ "transaction count, and it is counted in the month of the ORIGINAL transaction.",
				new String[] { "/api/v1/merchant/**" },
				schemes(API_KEY_AUTH, new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
						.name("X-API-Key")
						.description("Tenant secret API key, e.g. `kod_EXAMPLE...`. Scopes limit what each key can do.")));
	}

	@Bean
	GroupedOpenApi widgetApi() {
		return group("widget", "Widget API",
				"Used by the checkout widget in the customer's browser. EVERY request needs BOTH headers: the one-time session "
						+ "token in `X-Checkout-Token` (the session is derived from it) and the public key of the API key that created "
						+ "the session in `X-Public-Key`. A missing, wrong or mismatched public key, a deactivated or expired key and a "
						+ "blocked tenant all answer the same generic 401 as a bad token, so nothing reveals which part failed. The "
						+ "public key is not a secret (see the Merchant API for what it does and does not protect). The request "
						+ "origin must be allowed by the tenant's settings.",
				new String[] { "/api/v1/checkout/**" }, widgetSchemes());
	}

	private static Map<String, SecurityScheme> schemes(String name, SecurityScheme scheme) {
		return Map.of(name, scheme);
	}

	private static Map<String, SecurityScheme> widgetSchemes() {
		Map<String, SecurityScheme> schemes = new LinkedHashMap<>();
		schemes.put(CHECKOUT_TOKEN, new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
				.name("X-Checkout-Token")
				.description("One-time checkout session token returned when the session is created."));
		schemes.put(PUBLIC_KEY, new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
				.name("X-Public-Key")
				.description("Public key (`kod_pk_...`) of the API key that created the session. It is not a secret: it "
						+ "identifies the integration, it does not authenticate it on its own."));
		return schemes;
	}

	/** Explains the rate limits in every group (the figures are the defaults of the {@code kodicia.ratelimit.*} properties). */
	private static final String RATE_LIMITS = "**Rate limits:** a request beyond a limit is answered `429 Too Many Requests` "
			+ "(`application/problem+json`, the fixed detail `Too many requests. Please retry later.`) with a `Retry-After` header "
			+ "holding the whole seconds to wait. Limits are per application instance and configurable; the figures here are the "
			+ "defaults. On top of the limits below every client IP address may send 600 requests per minute to the whole API. "
			+ "The client address is the one the server sees (`X-Forwarded-For` is never trusted). Health checks and this "
			+ "documentation are never limited.";

	private static final Map<String, String> RATE_LIMIT_DETAILS = Map.of(
			"merchant", "Limits are per API key (`X-API-Key`): 600 requests per minute with bursts of up to 100, and 120 "
					+ "checkout sessions created per minute. Requests whose key is invalid are also limited to 60 per minute per "
					+ "IP address. A limited request is answered before the key is even looked up.",
			"widget", "Limits are per checkout session token (`X-Checkout-Token`): 120 requests per minute (the widget polls "
					+ "about 30 times a minute), and 300 per minute per IP address. A CORS preflight carries no token, so it only "
					+ "counts against the IP address. A 429 carries the CORS headers the browser needs to read it when the "
					+ "request has a well-formed `Origin`.",
			"admin", "Limits are per platform user: 600 requests per minute once the token is accepted. Requests without a valid "
					+ "token only count against the IP address allowance.",
			"tenant", "Limits are per tenant user: 600 requests per minute once the token is accepted. Requests without a valid "
					+ "token only count against the IP address allowance.",
			"auth", "Limits are per IP address: 20 per minute across both login endpoints. A limited request is answered 429 "
					+ "and never reaches the credentials check. "
					+ "Repeated failed logins for one account from one IP address get that address temporarily blocked for that "
					+ "account (other addresses and other accounts are not affected, and the block lifts by itself). A blocked "
					+ "attempt is answered with the same 401 `Invalid credentials.` as any other failure, even if the password is "
					+ "correct, so the block is never revealed in a response.",
			"webhooks", "Limits are per endpoint key (the random key in the URL): 120 notifications per minute, and 300 per "
					+ "minute per IP address. A limited notification gets a plain 429, not the provider's own JSON.");

	private GroupedOpenApi group(String name, String displayName, String description, String[] paths,
			Map<String, SecurityScheme> schemes) {
		String documented = description + "\n\n" + RATE_LIMITS + " " + RATE_LIMIT_DETAILS.getOrDefault(name, "");
		return GroupedOpenApi.builder().group(name).displayName(displayName).pathsToMatch(paths)
				.addOperationCustomizer(new RequiredPermissionCustomizer(name))
				.addOpenApiCustomizer(info(documented))
				.addOpenApiCustomizer(security(schemes))
				.addOpenApiCustomizer(new ProblemResponsesCustomizer(name)).build();
	}

	private OpenApiCustomizer info(String description) {
		return (OpenAPI api) -> api.info(new Info().title(TITLE).version(version).description(INTRO + "\n\n" + description));
	}

	/** One security requirement naming ALL the schemes (OpenAPI: every scheme inside one requirement is needed). */
	private OpenApiCustomizer security(Map<String, SecurityScheme> schemes) {
		return (OpenAPI api) -> {
			if (schemes.isEmpty()) {
				return;
			}
			if (api.getComponents() == null) {
				api.components(new Components());
			}
			schemes.forEach((name, scheme) -> api.getComponents().addSecuritySchemes(name, scheme));
			SecurityRequirement requirement = new SecurityRequirement();
			schemes.keySet().forEach(requirement::addList);
			if (api.getPaths() != null) {
				api.getPaths().values().forEach(item -> item.readOperations().forEach(op -> op.addSecurityItem(requirement)));
			}
		};
	}
}
