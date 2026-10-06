package com.kodicia.billing.docs;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** One OpenAPI document per audience: admin (internal dashboard), merchant (tenant backends) and widget (checkout). */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

	static final String API_KEY_AUTH = "ApiKeyAuth";
	static final String CHECKOUT_TOKEN = "CheckoutToken";

	private static final String TITLE = "Kodicia Billing API";
	private static final String INTRO = "Payment gateway provider for Ecuador. All amounts are in USD with 2 decimals. "
			+ "Errors are RFC 7807 problem documents (`application/problem+json`).";

	private final String version;

	OpenApiConfig(@Value("${kodicia.docs.version:0.0.0-dev}") String version) {
		this.version = version;
	}

	@Bean
	GroupedOpenApi adminApi() {
		return group("admin", "Admin API",
				"Internal API for the dashboard: tenants, gateways, users, API keys, settings and limits. "
						+ "**It currently has no authentication** (dashboard login is coming); do not expose it publicly.",
				new String[] { "/api/v1/tenants/**", "/api/v1/gateways/**" }, null, null);
	}

	@Bean
	GroupedOpenApi merchantApi() {
		return group("merchant", "Merchant API",
				"For tenants' backends. Authenticate with the secret key in the `X-API-Key` header.\n\n"
						+ "**Checkout flow:** your backend creates a checkout session with the secret key and receives a one-time "
						+ "`token` (returned only once). Your frontend hands that token to the widget, which pays the session "
						+ "with the `X-Checkout-Token` header (see the Widget API). Afterwards read the session or its "
						+ "transaction with this API.",
				new String[] { "/api/v1/merchant/**" }, API_KEY_AUTH,
				new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-API-Key")
						.description("Tenant secret API key, e.g. `kod_EXAMPLE...`. Scopes limit what each key can do."));
	}

	@Bean
	GroupedOpenApi widgetApi() {
		return group("widget", "Widget API",
				"Used by the checkout widget in the customer's browser. Authenticate with the one-time session token in "
						+ "the `X-Checkout-Token` header; the session is derived from the token. The request origin must "
						+ "be allowed by the tenant's settings.",
				new String[] { "/api/v1/checkout/**" }, CHECKOUT_TOKEN,
				new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
						.name("X-Checkout-Token").description("One-time checkout session token returned when the session is created."));
	}

	private GroupedOpenApi group(String name, String displayName, String description, String[] paths, String schemeName,
			SecurityScheme scheme) {
		return GroupedOpenApi.builder().group(name).displayName(displayName).pathsToMatch(paths)
				.addOpenApiCustomizer(info(description))
				.addOpenApiCustomizer(security(schemeName, scheme))
				.addOpenApiCustomizer(new ProblemResponsesCustomizer(name)).build();
	}

	private OpenApiCustomizer info(String description) {
		return (OpenAPI api) -> api.info(new Info().title(TITLE).version(version).description(INTRO + "\n\n" + description));
	}

	private OpenApiCustomizer security(String schemeName, SecurityScheme scheme) {
		return (OpenAPI api) -> {
			if (schemeName == null) {
				return;
			}
			if (api.getComponents() == null) {
				api.components(new Components());
			}
			api.getComponents().addSecuritySchemes(schemeName, scheme);
			SecurityRequirement requirement = new SecurityRequirement().addList(schemeName);
			if (api.getPaths() != null) {
				api.getPaths().values().forEach(item -> item.readOperations().forEach(op -> op.addSecurityItem(requirement)));
			}
		};
	}
}
