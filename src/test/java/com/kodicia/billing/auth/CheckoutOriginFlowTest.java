package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** End to end: allowedOrigins managed through the settings API and enforced (with CORS) on the widget API. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import({ CheckoutOriginFlowTest.Probe.class, AdminAuthTestConfig.class })
class CheckoutOriginFlowTest {

	static final String PATH = "/api/v1/checkout/origin-probe";
	static final String HEADER = "X-Checkout-Token";
	static final String PUBLIC_HEADER = "X-Public-Key";
	static final String SHOP = "https://shop.example.com";
	static final String EVIL = "https://evil.example.net";

	static class FakeLookup implements CheckoutSessionLookup {
		final Map<String, CheckoutSessionAccess> byHash = new HashMap<>();
		final List<String> lookups = new ArrayList<>();

		@Override
		public Optional<CheckoutSessionAccess> findByTokenHash(String tokenHash) {
			lookups.add(tokenHash);
			return Optional.ofNullable(byHash.get(tokenHash));
		}
	}

	@TestConfiguration
	static class Probe {

		@Bean
		@Primary
		FakeLookup originFakeLookup() {
			return new FakeLookup();
		}

		@Bean
		@Primary
		FakePublicKeys originFakePublicKeys() {
			return new FakePublicKeys();
		}

		@RestController
		static class ProbeController {

			@GetMapping(PATH)
			String probe() {
				return "ok";
			}
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	TenantRepository tenants;
	@Autowired
	FakeLookup lookup;
	@Autowired
	FakePublicKeys publicKeys;

	Tenant tenantA;
	Tenant tenantB;
	String tokenA = "chk_a_" + UUID.randomUUID();
	String tokenB = "chk_b_" + UUID.randomUUID();

	@BeforeEach
	void seed() {
		lookup.byHash.clear();
		lookup.lookups.clear();
		publicKeys.clear();
		tenantA = newTenant();
		tenantB = newTenant();
		session(tokenA, tenantA, CheckoutSessionAccess.State.OPEN, Instant.now().plus(10, ChronoUnit.MINUTES));
		session(tokenB, tenantB, CheckoutSessionAccess.State.OPEN, Instant.now().plus(10, ChronoUnit.MINUTES));
	}

	private Tenant newTenant() {
		return tenants.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
	}

	private void session(String token, Tenant tenant, CheckoutSessionAccess.State state, Instant expiresAt) {
		Long apiKeyId = tenant.getId() + 2000;
		lookup.byHash.put(ApiKeySecrets.hash(token), new CheckoutSessionAccess(tenant.getId() + 1000, UUID.randomUUID(),
				tenant.getId(), state, expiresAt, null, apiKeyId));
		publicKeys.register(publicKeyOf(token), apiKeyId, tenant.getId());
	}

	/** The fake public key registered for the session of {@code token}. */
	private static String publicKeyOf(String token) {
		return "kod_pk_for_" + token;
	}

	private void setOrigins(Tenant tenant, String jsonArray) throws Exception {
		mvc.perform(put("/api/v1/tenants/" + tenant.getPublicId() + "/settings").contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowedOrigins\":" + jsonArray + "}")).andExpect(status().isOk());
	}

	private ResultActions call(String token, String origin) throws Exception {
		MockHttpServletRequestBuilder req = get(PATH);
		if (token != null) {
			req = req.header(HEADER, token).header(PUBLIC_HEADER, publicKeyOf(token));
		}
		if (origin != null) {
			req = req.header("Origin", origin);
		}
		return mvc.perform(req);
	}

	private void assertNoCorsHeaders(ResultActions r) throws Exception {
		var response = r.andReturn().getResponse();
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isNull();
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	// ---- preflight ----

	@Test
	void preflightIsAnsweredForAnyOriginWithoutTokenOrTenant() throws Exception {
		for (String origin : new String[] { SHOP, EVIL, "http://localhost:3000" }) {
			ResultActions r = mvc.perform(options(PATH).header("Origin", origin)
					.header("Access-Control-Request-Method", "POST")
					.header("Access-Control-Request-Headers", "x-checkout-token,x-public-key,content-type"))
					.andExpect(status().isNoContent());
			var response = r.andReturn().getResponse();
			assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(origin);
			assertThat(response.getHeader("Access-Control-Allow-Methods")).isEqualTo("GET, POST, OPTIONS");
			assertThat(response.getHeader("Access-Control-Allow-Headers")).isEqualTo("X-Checkout-Token, X-Public-Key, Content-Type");
			assertThat(response.getHeader("Access-Control-Max-Age")).isEqualTo("600");
			assertThat(response.getHeaders("Vary")).contains("Origin");
			assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
		}
		assertThat(lookup.lookups).isEmpty();
	}

	@Test
	void preflightWorksOnEverySubPathOfTheWidgetApi() throws Exception {
		mvc.perform(options("/api/v1/checkout/session/pay").header("Origin", SHOP)
				.header("Access-Control-Request-Method", "POST")).andExpect(status().isNoContent());
		mvc.perform(options("/api/v1/checkout/session").header("Origin", SHOP)
				.header("Access-Control-Request-Method", "GET")).andExpect(status().isNoContent());
	}

	@Test
	void preflightNeverUsesWildcardAndNeverReflectsMalformedOrigins() throws Exception {
		for (String origin : new String[] { "https://bad origin", "https://evil.test\r\nX-Injected: 1", "*",
				"https://a.test, https://b.test", "<script>" }) {
			ResultActions r = mvc.perform(options(PATH).header("Origin", origin)
					.header("Access-Control-Request-Method", "GET"));
			assertThat(r.andReturn().getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
			assertThat(r.andReturn().getResponse().getHeader("X-Injected")).isNull();
		}
	}

	@Test
	void optionsWithoutPreflightHeadersIsNotAPreflightAndStillNeedsAToken() throws Exception {
		mvc.perform(options(PATH).header("Origin", SHOP)).andExpect(status().isUnauthorized());
		mvc.perform(options(PATH)).andExpect(status().isUnauthorized());
	}

	// ---- real requests ----

	@Test
	void allowedOriginPassesAndGetsAllowOriginAndVary() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		ResultActions r = call(tokenA, SHOP).andExpect(status().isOk()).andExpect(content().string("ok"));

		var response = r.andReturn().getResponse();
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(SHOP);
		assertThat(response.getHeaders("Vary")).contains("Origin");
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	@Test
	void originHeaderCaseIsNormalizedAndTheStoredValueIsEchoed() throws Exception {
		setOrigins(tenantA, "[\"HTTPS://Shop.Example.COM\"]");

		ResultActions r = call(tokenA, "HTTPS://SHOP.example.com").andExpect(status().isOk());

		assertThat(r.andReturn().getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo(SHOP);
	}

	@Test
	void otherOriginIs403ProblemDetailWithoutLeakingTheListOrCorsHeaders() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\",\"https://second.example.com\"]");

		ResultActions r = call(tokenA, EVIL).andExpect(status().isForbidden())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.detail").exists());

		String body = r.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("shop.example.com").doesNotContain("second.example.com")
				.doesNotContain("evil.example.net").doesNotContain(tokenA);
		assertNoCorsHeaders(r);
	}

	@Test
	void noOriginHeaderIsNotBlockedAndGetsNoAllowOrigin() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		assertNoCorsHeaders(call(tokenA, null).andExpect(status().isOk()));
		// A tenant with no allowed origins also serves non-browser clients: the token is the authentication.
		assertNoCorsHeaders(call(tokenB, null).andExpect(status().isOk()));
	}

	@Test
	void tenantWithNoAllowedOriginsRejectsAnyOrigin() throws Exception {
		call(tokenB, SHOP).andExpect(status().isForbidden());
		call(tokenB, "http://localhost:3000").andExpect(status().isForbidden());

		setOrigins(tenantB, "[\"" + SHOP + "\"]");
		setOrigins(tenantB, "[]");
		call(tokenB, SHOP).andExpect(status().isForbidden());
	}

	@Test
	void literalNullOriginAndMalformedOriginsAreRejected() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		for (String origin : new String[] { "null", "", SHOP + "/", SHOP + ":8443", "http://shop.example.com",
				"https://shop.example.com.evil.test", "https://evil.shop.example.com", "*" }) {
			call(tokenA, origin).andExpect(status().isForbidden());
		}
	}

	@Test
	void repeatedOriginHeadersAreRejected() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		mvc.perform(get(PATH).header(HEADER, tokenA).header(PUBLIC_HEADER, publicKeyOf(tokenA)).header("Origin", SHOP)
				.header("Origin", SHOP))
				.andExpect(status().isForbidden());
	}

	@Test
	void editingOriginsTakesEffectOnTheNextRequest() throws Exception {
		call(tokenA, SHOP).andExpect(status().isForbidden());

		setOrigins(tenantA, "[\"" + SHOP + "\"]");
		call(tokenA, SHOP).andExpect(status().isOk());
		call(tokenA, EVIL).andExpect(status().isForbidden());

		setOrigins(tenantA, "[\"" + EVIL + "\"]");
		call(tokenA, SHOP).andExpect(status().isForbidden());
		call(tokenA, EVIL).andExpect(status().isOk());
	}

	@Test
	void originsOfOneTenantNeverApplyToAnotherTenantsSession() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");
		setOrigins(tenantB, "[\"https://other.example.org\"]");

		call(tokenA, SHOP).andExpect(status().isOk());
		call(tokenB, SHOP).andExpect(status().isForbidden());
		call(tokenB, "https://other.example.org").andExpect(status().isOk());
		call(tokenA, "https://other.example.org").andExpect(status().isForbidden());
	}

	@Test
	void authenticationStillComesFirstForUnknownTokens() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		call("chk_unknown", SHOP).andExpect(status().isUnauthorized());
		call(null, SHOP).andExpect(status().isUnauthorized());
	}

	@Test
	void originIsCheckedBeforeSessionStateSoAForeignOriginLearnsNothingAboutIt() throws Exception {
		String expired = "chk_expired_" + UUID.randomUUID();
		session(expired, tenantA, CheckoutSessionAccess.State.OPEN, Instant.now().minusSeconds(5));
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		call(expired, EVIL).andExpect(status().isForbidden());
		call(expired, SHOP).andExpect(status().isGone());
	}

	@Test
	void aWrongPublicKeyIs401BeforeTheOriginIsEvaluatedAndCarriesNoCorsHeaders() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");
		String expired = "chk_expired_" + UUID.randomUUID();
		session(expired, tenantA, CheckoutSessionAccess.State.OPEN, Instant.now().minusSeconds(5));

		// Tenant B's key with tenant A's token: neither the origin (403) nor the state (410) is ever reached.
		for (String origin : new String[] { SHOP, EVIL }) {
			ResultActions r = mvc.perform(get(PATH).header(HEADER, tokenA).header(PUBLIC_HEADER, publicKeyOf(tokenB))
					.header("Origin", origin)).andExpect(status().isUnauthorized());
			assertNoCorsHeaders(r);
			assertThat(r.andReturn().getResponse().getHeaders("Vary")).doesNotContain("Origin");
		}
		mvc.perform(get(PATH).header(HEADER, expired).header(PUBLIC_HEADER, publicKeyOf(tokenB)).header("Origin", SHOP))
				.andExpect(status().isUnauthorized());
	}

	// ---- merchant API ----

	@Test
	void merchantApiGetsNoCorsHeadersAtAll() throws Exception {
		setOrigins(tenantA, "[\"" + SHOP + "\"]");

		ResultActions get = mvc.perform(get("/api/v1/merchant/anything").header("Origin", SHOP))
				.andExpect(status().isUnauthorized());
		assertNoCorsHeaders(get);
		ResultActions pre = mvc.perform(options("/api/v1/merchant/anything").header("Origin", SHOP)
				.header("Access-Control-Request-Method", "GET"));
		assertNoCorsHeaders(pre);
		assertThat(pre.andReturn().getResponse().getHeader("Access-Control-Allow-Methods")).isNull();
		assertThat(pre.andReturn().getResponse().getStatus()).isNotEqualTo(204);
	}
}
