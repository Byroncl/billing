package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The limiter inside the real filter chain: ordering against the authentication filters and each surface over HTTP. */
@org.springframework.transaction.annotation.Transactional
class RateLimitHttpTest extends RateLimitIntegrationTestBase {

	@Autowired
	PlatformUserRepository users;

	private int status(MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request).andReturn().getResponse().getStatus();
	}

	private MockHttpServletRequestBuilder merchant(String key) {
		return from(get("/api/v1/merchant/rl-ping").header("X-API-Key", key), ADDRESS);
	}

	private MockHttpServletRequestBuilder widget(String token, String address) {
		return from(get("/api/v1/checkout/session").header("X-Checkout-Token", token).header("X-Public-Key", "kod_pk_x"),
				address);
	}

	private MockHttpServletRequestBuilder notification(String key, String address) {
		return from(post("/api/v1/webhooks/payphone/" + key + "/NotificacionPago").contentType(MediaType.APPLICATION_JSON)
				.content("{}"), address);
	}

	private MockHttpServletRequestBuilder login(String kind, String address) {
		return from(post("/api/v1/auth/" + kind + "/login").contentType(MediaType.APPLICATION_JSON).content("{}"),
				address);
	}

	private MockHttpServletRequestBuilder admin(String bearer, String address) {
		return from(get("/api/v1/admin/rl-ping").header("Authorization", bearer), address);
	}

	// ------------------------------------------------------------------------------------------------- coarse

	@Test
	void theCoarsePerIpBucketLimitsEverythingExceptTheNeverLimitedPaths() throws Exception {
		for (int i = 0; i < 60; i++) {
			assertThat(status(from(get("/actuator/health"), ADDRESS))).isNotEqualTo(429);
			assertThat(status(from(get("/v3/api-docs/merchant"), ADDRESS))).isNotEqualTo(429);
			assertThat(status(from(get("/scalar"), ADDRESS))).isNotEqualTo(429);
		}
		for (int i = 0; i < 50; i++) {
			assertThat(status(from(get("/api/v1/rl-other"), ADDRESS))).isEqualTo(200);
		}
		assertThat(status(from(get("/api/v1/rl-other"), ADDRESS))).isEqualTo(429);
		assertThat(status(from(get("/api/v1/rl-other"), "198.51.100.11"))).isEqualTo(200);
		// the health probe is still answered while the address is limited everywhere else
		assertThat(status(from(get("/actuator/health"), ADDRESS))).isEqualTo(200);
	}

	// -------------------------------------------------------------------------------------------------- login

	@Test
	void theLoginEndpointsAreLimitedPerIpAndTheLimitedRequestNeverReachesTheLoginLogic() throws Exception {
		assertThat(status(login("platform", ADDRESS))).isNotEqualTo(429);
		assertThat(status(login("tenant", ADDRESS))).isNotEqualTo(429);
		assertThat(status(login("platform", ADDRESS))).isNotEqualTo(429);

		MockHttpServletResponse limited = mvc.perform(login("platform", ADDRESS)).andReturn().getResponse();

		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Retry-After")).isEqualTo("1");
		assertThat(status(login("platform", "198.51.100.12"))).isNotEqualTo(429);
	}

	@Test
	void everyLoginPathVariantSharesTheBucket() throws Exception {
		for (String path : List.of("/api/v1/auth/platform/login", "/api/v1/auth/platform/login/",
				"/api/v1//auth/platform/login")) {
			assertThat(status(from(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"), ADDRESS)))
					.isNotEqualTo(429);
		}
		assertThat(status(from(post("/API/V1/AUTH/platform/login").contentType(MediaType.APPLICATION_JSON).content("{}"),
				ADDRESS))).isEqualTo(429);
	}

	// ------------------------------------------------------------------------------------------------ merchant

	@Test
	void aLimitedMerchantRequestNeverReachesTheAuthenticator() throws Exception {
		for (int i = 0; i < 4; i++) {
			assertThat(status(merchant(VALID_KEY + "a"))).isEqualTo(200);
		}
		verify(authenticator, times(4)).authenticate(any());

		assertThat(status(merchant(VALID_KEY + "a"))).isEqualTo(429);
		assertThat(status(merchant(VALID_KEY + "a"))).isEqualTo(429);

		verify(authenticator, times(4)).authenticate(any()); // not asked again: no lookup for a limited request
		assertThat(status(merchant(VALID_KEY + "b"))).isEqualTo(200);
	}

	@Test
	void anInvalidKeyIsAnswered401ByTheRealFilterAndChargedToThePerIpBucketUntilItBlocksBeforeTheLookup() throws Exception {
		for (int i = 0; i < 3; i++) {
			assertThat(status(merchant("kod_unknown_" + i))).isEqualTo(401);
		}
		verify(authenticator, times(3)).authenticate(any());

		MockHttpServletResponse blocked = mvc.perform(merchant("kod_unknown_3")).andReturn().getResponse();

		assertThat(blocked.getStatus()).isEqualTo(429);
		verify(authenticator, times(3)).authenticate(any()); // blocked BEFORE the lookup
		// another address is unaffected, and valid keys from it never charge the invalid-key bucket
		for (int i = 0; i < 4; i++) {
			assertThat(status(from(get("/api/v1/merchant/rl-ping").header("X-API-Key", VALID_KEY + "z"), "198.51.100.20")))
					.isEqualTo(200);
		}
		assertThat(status(from(get("/api/v1/merchant/rl-ping").header("X-API-Key", "kod_unknown_x"), "198.51.100.20")))
				.isEqualTo(401);
	}

	@Test
	void aMissingKeyIsInvalidWithoutAnyLookupAndCountsAgainstTheSameBucket() throws Exception {
		for (int i = 0; i < 3; i++) {
			assertThat(status(from(get("/api/v1/merchant/rl-ping"), ADDRESS))).isEqualTo(401);
		}
		assertThat(status(from(get("/api/v1/merchant/rl-ping"), ADDRESS))).isEqualTo(429);
		verifyNoInteractions(authenticator);
	}

	@Test
	void checkoutSessionCreationHasItsOwnPerKeyBucketAndARejectedPostDrainsNothing() throws Exception {
		String key = VALID_KEY + "creator";
		for (int i = 0; i < 2; i++) {
			assertThat(status(from(post("/api/v1/merchant/checkout-sessions").header("X-API-Key", key)
					.contentType(MediaType.APPLICATION_JSON).content("{}"), ADDRESS))).isNotEqualTo(429);
		}
		assertThat(status(from(post("/api/v1/merchant/checkout-sessions").header("X-API-Key", key)
				.contentType(MediaType.APPLICATION_JSON).content("{}"), ADDRESS))).isEqualTo(429);
		// the rejected post consumed none of the generic key tokens: 4 - 2 = 2 still there
		assertThat(status(merchant(key))).isEqualTo(200);
		assertThat(status(merchant(key))).isEqualTo(200);
		assertThat(status(merchant(key))).isEqualTo(429);
	}

	// -------------------------------------------------------------------------------------------------- widget

	@Test
	void aLimitedWidgetRequestNeverTouchesTheSessionLookup() throws Exception {
		for (int i = 0; i < 3; i++) {
			status(widget("tok_a", ADDRESS));
		}
		verify(sessions, times(3)).findByTokenHash(any());

		assertThat(status(widget("tok_a", ADDRESS))).isEqualTo(429);

		verify(sessions, times(3)).findByTokenHash(any());
		assertThat(status(widget("tok_b", ADDRESS))).isEqualTo(401);
		assertThat(status(widget("tok_c", ADDRESS))).isEqualTo(401);
		assertThat(status(widget("tok_d", ADDRESS))).isEqualTo(429); // the address bucket (5) is empty
		assertThat(status(widget("tok_d", "198.51.100.30"))).isEqualTo(401);
		verifyNoInteractions(publicKeys);
	}

	@Test
	void aRealPreflightCountsOnlyInThePerIpBucket() throws Exception {
		for (int i = 0; i < 5; i++) {
			assertThat(status(from(options("/api/v1/checkout/session/pay").header("Origin", "https://shop.example.com")
					.header("Access-Control-Request-Method", "POST").header("X-Checkout-Token", "tok_pf"), ADDRESS)))
					.isEqualTo(204);
		}
		MockHttpServletResponse limited = mvc.perform(from(options("/api/v1/checkout/session/pay")
				.header("Origin", "https://shop.example.com").header("Access-Control-Request-Method", "POST"), ADDRESS))
				.andReturn().getResponse();

		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://shop.example.com");
		assertThat(limited.getHeader("Access-Control-Allow-Methods")).isNull(); // not a preflight answer
		for (int i = 0; i < 3; i++) {
			assertThat(status(widget("tok_pf", "198.51.100.31"))).isEqualTo(401); // its token bucket was never charged
		}
	}

	// ------------------------------------------------------------------------------------------------ webhooks

	@Test
	void theNotificationEndpointIsLimitedPerKeyAndPerAddress() throws Exception {
		for (int i = 0; i < 3; i++) {
			assertThat(status(notification("rl-key-one", ADDRESS))).isEqualTo(200);
		}
		assertThat(status(notification("rl-key-one", ADDRESS))).isEqualTo(429);
		assertThat(status(notification("rl-key-Two", ADDRESS))).isEqualTo(200);
		assertThat(status(notification("rl-key-two", ADDRESS))).isEqualTo(200); // case is part of the key
		assertThat(status(notification("rl-key-three", ADDRESS))).isEqualTo(429); // 5 per address
		assertThat(status(notification("rl-key-three", "198.51.100.40"))).isEqualTo(200);
	}

	// --------------------------------------------------------------------------------------------------- admin

	private PlatformUser newUser() {
		return users.saveAndFlush(PlatformUser.create("rl-" + UUID.randomUUID() + "@kodicia.test", "HASH", "Rl", "User"));
	}

	@Test
	void anAuthenticatedPlatformUserIsLimitedPerUserAfterAuthentication() throws Exception {
		String alice = "Bearer " + adminTokens.tokenFor(newUser());
		String bob = "Bearer " + adminTokens.tokenFor(newUser());

		for (int i = 0; i < 3; i++) {
			assertThat(status(admin(alice, "198.51.100." + (50 + i)))).isEqualTo(200);
		}
		MockHttpServletResponse limited = mvc.perform(admin(alice, "198.51.100.60")).andReturn().getResponse();
		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Retry-After")).isEqualTo("10");
		assertThat(status(admin(bob, "198.51.100.50"))).isEqualTo(200);

		clock.advance(Duration.ofSeconds(9));
		assertThat(status(admin(alice, ADDRESS))).isEqualTo(429);
		clock.advance(Duration.ofSeconds(1));
		assertThat(status(admin(alice, ADDRESS))).isEqualTo(200);
	}

	@Test
	void unauthenticatedAdminAttemptsAreNotChargedToAnyUserAndStillAnswer401() throws Exception {
		for (int i = 0; i < 10; i++) {
			assertThat(status(from(get("/api/v1/admin/rl-ping"), ADDRESS))).isEqualTo(401);
			assertThat(status(admin("Bearer not.a.token", ADDRESS))).isEqualTo(401);
		}
		assertThat(registry.keys()).noneMatch(key -> key.startsWith("admin-user:"));
		assertThat(status(admin("Bearer " + adminTokens.tenantToken(), ADDRESS))).isEqualTo(403);
		assertThat(registry.keys()).noneMatch(key -> key.startsWith("admin-user:"));
	}

	// ------------------------------------------------------------------------------------------ client address

	@Test
	void aSpoofedForwardedHeaderChangesNothingOverTheRealStack() throws Exception {
		for (int i = 0; i < 50; i++) {
			assertThat(status(from(get("/api/v1/rl-other").header("X-Forwarded-For", "203.0.113." + i)
					.header("X-Real-IP", "10.0.0." + i), ADDRESS))).isEqualTo(200);
		}
		assertThat(status(from(get("/api/v1/rl-other").header("X-Forwarded-For", "203.0.113.250"), ADDRESS)))
				.isEqualTo(429);
		assertThat(status(from(get("/api/v1/rl-other"), "203.0.113.250"))).isEqualTo(200);
	}

	// --------------------------------------------------------------------------------------- variants over HTTP

	@Test
	void everyMerchantPathVariantAndHeaderPaddingChargesTheSameKeyBucketOverTheRealStack() throws Exception {
		List<String> variants = List.of("/api/v1/merchant/rl-ping", "/api/v1/merchant//rl-ping",
				"/api/v1/./merchant/rl-ping", "/API/V1/MERCHANT/rl-ping", "/api/v1/merchant/rl-ping;x=1");
		int limited = 0;
		for (String variant : variants) {
			if (status(from(get(variant).header("X-API-Key", VALID_KEY + "variants"), ADDRESS)) == 429) {
				limited++;
			}
		}
		assertThat(limited).isEqualTo(1);
	}

	// -------------------------------------------------------------------------------------------- hashed keys

	@Test
	void theRegistryNeverHoldsAClearSubject() throws Exception {
		status(merchant("kod_CLEARTEXTAPIKEY"));
		status(widget("tok_CLEARTEXTTOKEN", ADDRESS));
		status(notification("CLEARTEXTNOTIFYKEY", ADDRESS));

		assertThat(registry.keys()).isNotEmpty().allSatisfy(key -> assertThat(key).doesNotContain("CLEARTEXT")
				.doesNotContain(ADDRESS).matches("[a-z-]+:[A-Za-z0-9_-]{22}"));
	}

	// --------------------------------------------------------------------------------------------------- stats

	@Test
	void theStatsBeanSeesEveryAllowedAndLimitedRequest() throws Exception {
		for (int i = 0; i < 5; i++) {
			status(merchant(VALID_KEY + "stats"));
		}

		assertThat(stats.allowed("merchant-key")).isEqualTo(4);
		assertThat(stats.limited("merchant-key")).isEqualTo(1);
	}
}
