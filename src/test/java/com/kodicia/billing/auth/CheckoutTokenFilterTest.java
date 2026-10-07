package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest
@AutoConfigureMockMvc
@Import(CheckoutTokenFilterTest.Probe.class)
class CheckoutTokenFilterTest {

	static final String HEADER = "X-Checkout-Token";
	static final String PATH = "/api/v1/checkout/ping";
	static final String TOKEN = "chk_super-secret-token-value";
	static final String PUBLIC_HEADER = "X-Public-Key";
	static final String PUBLIC_KEY = "kod_pk_filterTestPublicKey0001";
	static final Long API_KEY_ID = 11L;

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
		@org.springframework.context.annotation.Primary
		FakeLookup fakeLookup() {
			return new FakeLookup();
		}

		@Bean
		@org.springframework.context.annotation.Primary
		FakePublicKeys fakePublicKeys() {
			return new FakePublicKeys();
		}

		@RestController
		static class ProbeController {

			@GetMapping("/api/v1/checkout/ping")
			String ping() {
				return CheckoutContext.require().publicId().toString();
			}
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	FakeLookup lookup;
	@Autowired
	FakePublicKeys publicKeys;

	@BeforeEach
	void reset() {
		lookup.byHash.clear();
		lookup.lookups.clear();
		publicKeys.clear();
	}

	private CheckoutSessionAccess session(CheckoutSessionAccess.State state, Instant expiresAt) {
		CheckoutSessionAccess s = new CheckoutSessionAccess(1L, UUID.randomUUID(), 7L, state, expiresAt, null, API_KEY_ID);
		lookup.byHash.put(ApiKeySecrets.hash(TOKEN), s);
		publicKeys.register(PUBLIC_KEY, API_KEY_ID, 7L);
		return s;
	}

	private ResultActions call(String token) throws Exception {
		return call(token, PUBLIC_KEY);
	}

	private ResultActions call(String token, String publicKey) throws Exception {
		var req = get(PATH);
		if (token != null) {
			req = req.header(HEADER, token);
		}
		if (publicKey != null) {
			req = req.header(PUBLIC_HEADER, publicKey);
		}
		return mvc.perform(req);
	}

	private void assertProblem(ResultActions r, int status) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.detail").exists());
		assertThat(r.andReturn().getResponse().getContentAsString()).doesNotContain(TOKEN);
	}

	@Test
	void missingTokenIs401() throws Exception {
		assertProblem(call(null), 401);
		assertThat(lookup.lookups).isEmpty();
	}

	@Test
	void blankTokenIs401() throws Exception {
		assertProblem(call(" "), 401);
	}

	@Test
	void unknownTokenIs401() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, Instant.now().plus(5, ChronoUnit.MINUTES));
		assertProblem(call("another-token"), 401);
	}

	@Test
	void openUnexpiredSessionPassesAndExposesIt() throws Exception {
		CheckoutSessionAccess s = session(CheckoutSessionAccess.State.OPEN, Instant.now().plus(5, ChronoUnit.MINUTES));
		call(TOKEN).andExpect(status().isOk()).andExpect(content().string(s.publicId().toString()));
	}

	@Test
	void missingPublicKeyIs401WithoutAnyLookup() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, Instant.now().plus(5, ChronoUnit.MINUTES));
		assertProblem(call(TOKEN, null), 401);
		assertProblem(call(TOKEN, " "), 401);
		assertThat(lookup.lookups).isEmpty();
		assertThat(publicKeys.lookups).isEmpty();
	}

	@Test
	void unknownPublicKeyIs401() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, Instant.now().plus(5, ChronoUnit.MINUTES));
		assertProblem(call(TOKEN, "kod_pk_someoneElsesKey0000000"), 401);
		assertThat(publicKeys.lookups).containsExactly("kod_pk_someoneElsesKey0000000");
	}

	@Test
	void publicKeyOfAnotherApiKeyIs401() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, Instant.now().plus(5, ChronoUnit.MINUTES));
		publicKeys.register(PUBLIC_KEY, API_KEY_ID + 1, 7L);
		assertProblem(call(TOKEN), 401);
	}

	@Test
	void lookupReceivesTheHashNeverTheRawToken() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, Instant.now().plus(5, ChronoUnit.MINUTES));
		call(TOKEN).andExpect(status().isOk());
		assertThat(lookup.lookups).containsExactly(ApiKeySecrets.hash(TOKEN));
	}

	@Test
	void expiredSessionIs410() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, Instant.now().minusSeconds(1));
		assertProblem(call(TOKEN), 410);
	}

	@Test
	void completedSessionIs410() throws Exception {
		session(CheckoutSessionAccess.State.COMPLETED, Instant.now().plus(5, ChronoUnit.MINUTES));
		assertProblem(call(TOKEN), 410);
	}

	@Test
	void cancelledSessionIs410() throws Exception {
		session(CheckoutSessionAccess.State.CANCELLED, Instant.now().plus(5, ChronoUnit.MINUTES));
		assertProblem(call(TOKEN), 410);
	}

	@Test
	void merchantPathsAreNotHandledByTheCheckoutFilter() throws Exception {
		// No API key: the merchant filter answers 401; the checkout filter must not interfere.
		mvc.perform(get("/api/v1/merchant/ping").header(HEADER, TOKEN)).andExpect(status().isUnauthorized());
		assertThat(lookup.lookups).isEmpty();
	}

	@Test
	void pathVariantsCannotBypassTheFilter() throws Exception {
		mvc.perform(get("/api/v1//checkout/ping")).andExpect(status().isUnauthorized());
		mvc.perform(get("/API/V1/CHECKOUT/ping")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/checkout/ping;x=1")).andExpect(status().isUnauthorized());
	}
}
