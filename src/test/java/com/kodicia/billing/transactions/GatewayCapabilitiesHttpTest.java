package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;

/**
 * HTTP-level behaviour of the gateway capabilities, written against raw JSON so it states the API contract without
 * touching the capability types: the merchant list, the read-only catalog field, the tenant restriction field and the
 * widget {@code features}. A gateway WITHOUT an adapter (random code) has no capability document at all.
 */
public class GatewayCapabilitiesHttpTest extends TransactionsTestSupport {

	static final String MERCHANT_GATEWAYS = "/api/v1/merchant/gateways";
	static final String CATALOG = "/api/v1/gateways";
	static final String SESSION = "/api/v1/checkout/session";

	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	com.kodicia.billing.roles.service.RoleAssignmentService roleAssignments;

	private String bearer() {
		return new AdminTokens(platformUsers, accessTokens, encoder, roleAssignments).bearer();
	}

	private ResultActions merchantList(String apiKey) throws Exception {
		var request = get(MERCHANT_GATEWAYS);
		if (apiKey != null) {
			request = request.header(KEY_HEADER, apiKey);
		}
		return mvc.perform(request);
	}

	// ---- merchant endpoint ----

	@Test
	void merchantListRequiresAnApiKey() throws Exception {
		merchantList(null).andExpect(status().isUnauthorized());
		merchantList("kod_unknown").andExpect(status().isUnauthorized());
	}

	@Test
	void merchantListRequiresTheGatewaysReadScope() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ, ApiKeyScope.TRANSACTIONS_CREATE);
		merchantList(m.apiKey()).andExpect(status().isForbidden());
	}

	@Test
	void merchantListShowsOnlyTheTenantsUsableGatewaysAndNothingSensitive() throws Exception {
		Merchant m = merchant(ApiKeyScope.GATEWAYS_READ);
		// A second enabled gateway, a disabled tenant gateway and one whose catalog entry is inactive: not listed.
		Gateway second = newGateway();
		enable(m.tenant(), second);
		Gateway disabledAtTenant = newGateway();
		TenantGateway off = enable(m.tenant(), disabledAtTenant);
		off.disable();
		tenantGateways.saveAndFlush(off);
		Gateway inactiveInCatalog = newGateway();
		enable(m.tenant(), inactiveInCatalog);
		inactiveInCatalog.deactivate();
		gateways.saveAndFlush(inactiveInCatalog);
		// Another tenant's gateway never shows up.
		Merchant other = merchant(ApiKeyScope.GATEWAYS_READ);

		String body = merchantList(m.apiKey()).andExpect(status().isOk()).andExpect(jsonPath("$.gateways", hasSize(2)))
				.andExpect(jsonPath("$.gateways[0]", hasKey("effectiveCapabilities")))
				.andExpect(jsonPath("$.gateways[0]", hasKey("code"))).andExpect(jsonPath("$.gateways[0]", hasKey("name")))
				.andReturn().getResponse().getContentAsString();

		assertThat(body).contains(m.code()).contains(second.getCode()).doesNotContain(disabledAtTenant.getCode())
				.doesNotContain(inactiveInCatalog.getCode()).doesNotContain(other.code());
		assertThat(body).doesNotContain("gw-secret").doesNotContain("credentials").doesNotContain("publicId")
				.doesNotContain(m.tenantGateway().getPublicId().toString())
				.doesNotContain(m.gateway().getPublicId().toString())
				.doesNotContain(m.tenant().getPublicId().toString()).doesNotContain("tenant");
	}

	@Test
	void merchantListIsEmptyWhenTheTenantHasNoUsableGateway() throws Exception {
		Merchant m = merchant(ApiKeyScope.GATEWAYS_READ);
		m.tenantGateway().disable();
		tenantGateways.saveAndFlush(m.tenantGateway());

		merchantList(m.apiKey()).andExpect(status().isOk()).andExpect(jsonPath("$.gateways", hasSize(0)));
	}

	// ---- catalog: capabilities are read-only ----

	@Test
	void catalogResponsesCarryTheReadOnlyCapabilityFields() throws Exception {
		Gateway g = newGateway();

		mvc.perform(get(CATALOG + "/{id}", g.getPublicId()).header("Authorization", bearer()))
				.andExpect(status().isOk()).andExpect(jsonPath("$", hasKey("capabilities")))
				.andExpect(jsonPath("$", hasKey("capabilitiesSyncedAt")));
	}

	@Test
	void creatingACatalogGatewayWithCapabilitiesIsRejected() throws Exception {
		for (String extra : new String[] { "\"capabilities\":{\"version\":1}", "\"capabilities\":null",
				"\"capabilitiesSyncedAt\":\"2026-01-01T00:00:00Z\"" }) {
			String code = "NEW" + UUID.randomUUID().toString().substring(0, 8).replace("-", "").toUpperCase();
			mvc.perform(post(CATALOG).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
					.content("{\"code\":\"" + code + "\",\"name\":\"N\"," + extra + "}"))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("read-only")));
			assertThat(gateways.existsByCode(code)).as(extra).isFalse();
		}
	}

	@Test
	void patchingACatalogGatewayWithCapabilitiesIsRejectedAndNothingChanges() throws Exception {
		Gateway g = newGateway();

		mvc.perform(patch(CATALOG + "/{id}", g.getPublicId()).header("Authorization", bearer())
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Renamed\",\"capabilities\":{}}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("read-only")));

		assertThat(gateways.findById(g.getId()).orElseThrow().getName()).isEqualTo("Gateway name");
	}

	@Test
	void otherUnknownPropertiesAreStillIgnoredAsBefore() throws Exception {
		String code = "NEW" + UUID.randomUUID().toString().substring(0, 8).replace("-", "").toUpperCase();
		mvc.perform(post(CATALOG).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"code\":\"" + code + "\",\"name\":\"N\",\"somethingElse\":1}"))
				.andExpect(status().isCreated());
	}

	// ---- tenant gateways: restrictions ----

	private String tenantGatewayBody(Gateway g, String disabled) {
		return "{\"gatewayPublicId\":\"" + g.getPublicId() + "\",\"credentials\":{\"apiKey\":\"k-1\"}"
				+ (disabled == null ? "" : ",\"disabledCapabilities\":" + disabled) + "}";
	}

	@Test
	void tenantGatewayResponsesCarryDisabledAndEffectiveCapabilities() throws Exception {
		Tenant tenant = merchant(ApiKeyScope.GATEWAYS_READ).tenant();
		Gateway g = newGateway();

		mvc.perform(post("/api/v1/tenants/{t}/gateways", tenant.getPublicId()).header("Authorization", bearer())
				.contentType(MediaType.APPLICATION_JSON).content(tenantGatewayBody(g, null)))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.disabledCapabilities", hasSize(0)))
				.andExpect(jsonPath("$", hasKey("effectiveCapabilities")));
	}

	@Test
	void disablingACapabilityOfAGatewayWithoutAdapterIsRejected() throws Exception {
		Tenant tenant = merchant(ApiKeyScope.GATEWAYS_READ).tenant();
		Gateway g = newGateway();

		mvc.perform(post("/api/v1/tenants/{t}/gateways", tenant.getPublicId()).header("Authorization", bearer())
				.contentType(MediaType.APPLICATION_JSON).content(tenantGatewayBody(g, "[\"LINK_PAYMENT\"]")))
				.andExpect(status().isBadRequest());
		assertThat(tenantGateways.existsByTenantIdAndGatewayId(tenant.getId(), g.getId())).isFalse();
	}

	// ---- widget features ----

	@Test
	void theWidgetSessionViewCarriesOnlySafeFeatureBooleans() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Seeded s = seedOpenSession(m, "15.00");

		mvc.perform(get(SESSION).headers(widgetHeaders(s.token()))).andExpect(status().isOk())
				.andExpect(jsonPath("$.features.*", hasSize(3))).andExpect(jsonPath("$.features.bankSelection").value(false))
				.andExpect(jsonPath("$.features.linkPayment").value(false))
				.andExpect(jsonPath("$.features.directCharge").value(false))
				.andExpect(jsonPath("$.gatewayCode").value(m.code()));
	}
}
