package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The widget API needs BOTH {@code X-Checkout-Token} and {@code X-Public-Key}, and the public key must belong to the
 * API key that created the session. Over the real stack (rolled back per test).
 *
 * <p>Honest security note: a public key is NOT a secret. What protects the widget is the one-time token, the tenant's
 * allowed origins and the secret key needed to create sessions; the pair adds identification, a token that cannot be
 * used with another key's public key, kill-switch semantics for deactivated or expired keys, and rotation.
 */
public class PublicKeyWidgetApiTest extends TransactionsTestSupport {

	static final String SESSION = "/api/v1/checkout/session";
	static final String PAY = SESSION + "/pay";
	static final String RESULT = SESSION + "/result";
	static final String SHOP = "https://shop.example.com";
	static final JsonMapper JSON = JsonMapper.builder().build();

	record Endpoint(HttpMethod method, String path) {
	}

	static final List<Endpoint> ENDPOINTS = List.of(new Endpoint(HttpMethod.GET, SESSION),
			new Endpoint(HttpMethod.POST, PAY), new Endpoint(HttpMethod.GET, RESULT));

	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void captureLogs() {
		logs = new ListAppender<>();
		logs.start();
		((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
	}

	@AfterEach
	void releaseLogs() {
		((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
	}

	private Merchant newMerchant() {
		return merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
	}

	/** A second API key of the merchant's tenant, with its own secret and public key. */
	private ApiKey secondKey(Merchant m) {
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		return keys.saveAndFlush(ApiKey.create(m.tenant().getId(), "second",
				Set.of(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ), null, g.prefix(), g.hash(),
				Set.of(), new ApiKeySecrets().generatePublicKey()));
	}

	private ResultActions send(Endpoint e, String token, String... publicKeys) throws Exception {
		MockHttpServletRequestBuilder req = request(e.method(), e.path());
		if (token != null) {
			req = req.header(TOKEN_HEADER, token);
		}
		for (String publicKey : publicKeys) {
			req = req.header(PUBLIC_KEY_HEADER, publicKey);
		}
		return mvc.perform(req);
	}

	/** Everything a client can observe about an answer. */
	record Snap(int status, Map<String, List<String>> headers, String body) {
	}

	private static Snap snap(ResultActions r) throws Exception {
		MockHttpServletResponse response = r.andReturn().getResponse();
		Map<String, List<String>> headers = new TreeMap<>();
		for (String name : response.getHeaderNames()) {
			// The per-request correlation id (T39a) differs on every answer by design and says nothing about the failure.
			if (!name.equalsIgnoreCase("X-Request-Id")) {
				headers.put(name, response.getHeaders(name));
			}
		}
		return new Snap(response.getStatus(), headers, response.getContentAsString());
	}

	/** What a bad TOKEN (with a well-formed public key) answers on this endpoint. */
	private Snap badToken(Endpoint e) throws Exception {
		Snap s = snap(send(e, "chk_" + java.util.UUID.randomUUID(), UNKNOWN_PUBLIC_KEY));
		assertThat(s.status()).isEqualTo(401);
		return s;
	}

	private void assertOk(Endpoint e, Seeded s, String publicKey) throws Exception {
		send(e, s.token(), publicKey).andExpect(status().isOk());
	}

	private void assertGeneric401(Endpoint e, String why, ResultActions actual) throws Exception {
		Snap got = snap(actual);
		assertThat(got).as(e + " / " + why).isEqualTo(badToken(e));
	}

	// ---- happy path ----

	@Test
	void bothHeadersOpenGetSessionPayAndResult() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");

		assertOk(ENDPOINTS.get(0), s, m.publicKey());
		assertOk(ENDPOINTS.get(2), s, m.publicKey());
		send(ENDPOINTS.get(1), s.token(), m.publicKey()).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PENDING"));
		// After paying, the result is still readable (the exact-path exception) with both headers; the rest is 410.
		assertOk(ENDPOINTS.get(2), s, m.publicKey());
		send(ENDPOINTS.get(0), s.token(), m.publicKey()).andExpect(status().isGone());
		send(ENDPOINTS.get(1), s.token(), m.publicKey()).andExpect(status().isGone());
	}

	@Test
	void theTokenAloneOrThePublicKeyAloneIsNotEnough() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");

		for (Endpoint e : ENDPOINTS) {
			assertGeneric401(e, "token only", send(e, s.token()));
			assertGeneric401(e, "public key only", send(e, null, m.publicKey()));
			assertGeneric401(e, "neither", send(e, null));
		}
		assertThat(transactions.count()).isZero();
	}

	// ---- every failure is the same generic 401 ----

	@FunctionalInterface
	interface Scenario {
		/** Mutates the world and returns the token and public key header value(s) to send. */
		Attempt prepare(Merchant m, Seeded s) throws Exception;
	}

	record Attempt(String token, String... publicKeys) {
	}

	private Map<String, Scenario> scenarios() {
		Map<String, Scenario> all = new LinkedHashMap<>();
		all.put("wrong public key", (m, s) -> new Attempt(s.token(), UNKNOWN_PUBLIC_KEY));
		all.put("malformed public key", (m, s) -> new Attempt(s.token(), "not-a-public-key"));
		all.put("secret key sent as public key", (m, s) -> new Attempt(s.token(), m.apiKey()));
		all.put("public key with another case", (m, s) -> new Attempt(s.token(), m.publicKey().toUpperCase()));
		all.put("public key plus a suffix", (m, s) -> new Attempt(s.token(), m.publicKey() + "x"));
		all.put("public key minus a character",
				(m, s) -> new Attempt(s.token(), m.publicKey().substring(0, m.publicKey().length() - 1)));
		all.put("oversized public key header", (m, s) -> new Attempt(s.token(), "k".repeat(300)));
		all.put("blank public key header", (m, s) -> new Attempt(s.token(), "   "));
		all.put("repeated public key header", (m, s) -> new Attempt(s.token(), m.publicKey(), m.publicKey()));
		all.put("another tenant's public key", (m, s) -> new Attempt(s.token(), newMerchant().publicKey()));
		all.put("another key of the same tenant (did not create the session)",
				(m, s) -> new Attempt(s.token(), secondKey(m).getPublicKey()));
		all.put("deactivated key", (m, s) -> {
			m.key().deactivate();
			keys.saveAndFlush(m.key());
			return new Attempt(s.token(), m.publicKey());
		});
		all.put("expired key", (m, s) -> {
			m.key().update(null, null, Instant.now().minusSeconds(1), null);
			keys.saveAndFlush(m.key());
			return new Attempt(s.token(), m.publicKey());
		});
		all.put("blocked tenant", (m, s) -> {
			m.tenant().block();
			tenants.saveAndFlush(m.tenant());
			return new Attempt(s.token(), m.publicKey());
		});
		all.put("inactive tenant", (m, s) -> {
			m.tenant().deactivate();
			tenants.saveAndFlush(m.tenant());
			return new Attempt(s.token(), m.publicKey());
		});
		all.put("session created before T24 (NULL api_key_id)", (m, s) -> {
			Seeded old = seedSession(m.tenant(), m.tenantGateway(), "5.00", Instant.now().plus(15, ChronoUnit.MINUTES));
			assertThat(old.session().getApiKeyId()).isNull();
			return new Attempt(old.token(), m.publicKey());
		});
		return all;
	}

	@Test
	void everyPublicKeyFailureAnswersTheSameGeneric401AsABadTokenOnEveryEndpoint() throws Exception {
		Map<Endpoint, Snap> reference = new LinkedHashMap<>();
		for (Endpoint e : ENDPOINTS) {
			Snap s = badToken(e);
			assertThat(s.body()).contains("Missing or invalid checkout token or public key.");
			assertThat(s.headers()).containsOnlyKeys("Content-Type");
			reference.put(e, s);
		}

		for (var scenario : scenarios().entrySet()) {
			for (Endpoint e : ENDPOINTS) {
				Merchant m = newMerchant();
				Seeded s = seedOpenSession(m, "15.00");
				Attempt attempt = scenario.getValue().prepare(m, s);
				Snap got = snap(send(e, attempt.token(), attempt.publicKeys()));
				assertThat(got).as(scenario.getKey() + " on " + e).isEqualTo(reference.get(e));
				assertThat(got.body()).doesNotContain(attempt.token());
				for (String sent : attempt.publicKeys()) {
					assertThat(got.body()).doesNotContain(sent);
				}
				assertThat(transactions.count()).as("a rejected call never pays: " + scenario.getKey()).isZero();
				assertThat(sessions.findById(s.session().getId()).orElseThrow().getStatus().name()).isEqualTo("OPEN");
			}
		}
	}

	@Test
	void failuresAreCheckedBeforeOriginAndStateSoTheyLeakNothingElse() throws Exception {
		Merchant m = newMerchant();
		Seeded expired = seedSession(m, "5.00", Instant.now().minusSeconds(5));
		Seeded open = seedOpenSession(m, "5.00");
		Merchant stranger = newMerchant();
		for (Endpoint e : ENDPOINTS) {
			Snap reference = badToken(e);
			// Wrong key + expired session: 401, not 410.
			assertThat(snap(send(e, expired.token(), stranger.publicKey()))).isEqualTo(reference);
			// Wrong key + foreign origin: 401, not 403, and no CORS headers at all.
			Snap foreign = snap(mvc.perform(request(e.method(), e.path()).headers(widgetHeaders(open.token()))
					.header(PUBLIC_KEY_HEADER, stranger.publicKey()).header("Origin", "https://evil.example.net")));
			assertThat(foreign.status()).isEqualTo(401);
			assertThat(foreign.headers()).doesNotContainKeys("Access-Control-Allow-Origin", "Vary");
		}
		// With the right key the existing rules still apply: 410 for an expired session, 403 for a foreign origin.
		send(ENDPOINTS.get(0), expired.token(), m.publicKey()).andExpect(status().isGone());
		mvc.perform(request(HttpMethod.GET, SESSION).headers(widgetHeaders(open.token()))
				.header("Origin", "https://evil.example.net")).andExpect(status().isForbidden());
	}

	// ---- the key's life cycle kills in-flight sessions ----

	@Test
	void deactivatingAKeyKillsItsInFlightSessionsAndReactivatingRestoresThem() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");
		assertOk(ENDPOINTS.get(0), s, m.publicKey());

		m.key().deactivate();
		keys.saveAndFlush(m.key());
		assertGeneric401(ENDPOINTS.get(0), "deactivated", send(ENDPOINTS.get(0), s.token(), m.publicKey()));

		m.key().activate();
		keys.saveAndFlush(m.key());
		assertOk(ENDPOINTS.get(0), s, m.publicKey());
	}

	@Test
	void anExpiredKeyKillsItsInFlightSessions() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");

		m.key().update(null, null, Instant.now().plus(1, ChronoUnit.HOURS), null);
		keys.saveAndFlush(m.key());
		assertOk(ENDPOINTS.get(0), s, m.publicKey());

		m.key().update(null, null, Instant.now().minusSeconds(1), null);
		keys.saveAndFlush(m.key());
		assertGeneric401(ENDPOINTS.get(0), "expired", send(ENDPOINTS.get(0), s.token(), m.publicKey()));
	}

	@Test
	void aBlockedOrInactiveTenantIsRejectedAndRestoredWhenUnblocked() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");

		m.tenant().block();
		tenants.saveAndFlush(m.tenant());
		assertGeneric401(ENDPOINTS.get(0), "blocked", send(ENDPOINTS.get(0), s.token(), m.publicKey()));
		m.tenant().unblock();
		m.tenant().deactivate();
		tenants.saveAndFlush(m.tenant());
		assertGeneric401(ENDPOINTS.get(0), "inactive", send(ENDPOINTS.get(0), s.token(), m.publicKey()));
		m.tenant().activate();
		tenants.saveAndFlush(m.tenant());
		assertOk(ENDPOINTS.get(0), s, m.publicKey());
	}

	@Test
	void rotatingThePublicKeyKillsTheOldOneImmediatelyButTheSessionFollowsTheKey() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");
		String oldKey = m.publicKey();
		String newKey = new ApiKeySecrets().generatePublicKey();

		m.key().rotatePublicKey(newKey);
		keys.saveAndFlush(m.key());

		assertGeneric401(ENDPOINTS.get(0), "old public key", send(ENDPOINTS.get(0), s.token(), oldKey));
		assertOk(ENDPOINTS.get(0), s, newKey);
	}

	@Test
	void sessionsWithoutACreatingKeyAreRejectedEvenWithTheTenantsRealKey() throws Exception {
		Merchant m = newMerchant();
		Seeded old = seedSession(m.tenant(), m.tenantGateway(), "5.00", Instant.now().plus(15, ChronoUnit.MINUTES));

		for (Endpoint e : ENDPOINTS) {
			assertGeneric401(e, "NULL api_key_id", send(e, old.token(), m.publicKey()));
		}
		assertThat(transactions.count()).isZero();
	}

	@Test
	void allowedIpsOfTheKeyDoNotApplyToWidgetCalls() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");
		m.key().update(null, null, null, Set.of("203.0.113.0/24"));
		keys.saveAndFlush(m.key());

		// MockMvc calls come from 127.0.0.1, outside the allowlist: the merchant API would refuse, the widget does not.
		mvc.perform(request(HttpMethod.GET, "/api/v1/merchant/checkout-sessions/" + s.session().getPublicId())
				.header(KEY_HEADER, m.apiKey())).andExpect(status().isForbidden());
		assertOk(ENDPOINTS.get(0), s, m.publicKey());
	}

	// ---- sessions remember the key that created them ----

	private JsonNode createSession(String secret, String idempotencyKey, Merchant m) throws Exception {
		MockHttpServletRequestBuilder req = post(SESSIONS).header(KEY_HEADER, secret)
				.contentType(MediaType.APPLICATION_JSON).content("{\"externalId\":\"order-9\",\"amount\":10.00,"
						+ "\"gatewayCode\":\"" + m.code() + "\"}");
		if (idempotencyKey != null) {
			req = req.header("Idempotency-Key", idempotencyKey);
		}
		MvcResult r = mvc.perform(req).andExpect(status().isCreated()).andReturn();
		return JSON.readTree(r.getResponse().getContentAsString());
	}

	private CheckoutSession stored(JsonNode created) {
		return sessions.findAll().stream().filter(s -> s.getPublicId().toString().equals(created.get("publicId").asString()))
				.findFirst().orElseThrow();
	}

	@Test
	void aSessionCreatedThroughTheMerchantApiIsBoundToTheAuthenticatedKey() throws Exception {
		Merchant m = newMerchant();
		ApiKey second = secondKey(m);
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey third = keys.saveAndFlush(ApiKey.create(m.tenant().getId(), "third", Set.of(ApiKeyScope.TRANSACTIONS_CREATE),
				null, g.prefix(), g.hash(), Set.of(), new ApiKeySecrets().generatePublicKey()));

		JsonNode byFirst = createSession(m.apiKey(), null, m);
		JsonNode byThird = createSession(g.secret(), null, m);

		assertThat(stored(byFirst).getApiKeyId()).isEqualTo(m.key().getId());
		assertThat(stored(byThird).getApiKeyId()).isEqualTo(third.getId());
		String firstToken = byFirst.get("token").asString();
		String thirdToken = byThird.get("token").asString();
		Endpoint get = ENDPOINTS.get(0);
		send(get, firstToken, m.publicKey()).andExpect(status().isOk());
		send(get, thirdToken, third.getPublicKey()).andExpect(status().isOk());
		// Same tenant, but not the creator: rejected, whichever way round.
		assertGeneric401(get, "first key + third token", send(get, thirdToken, m.publicKey()));
		assertGeneric401(get, "third key + first token", send(get, firstToken, third.getPublicKey()));
		assertGeneric401(get, "uninvolved key", send(get, firstToken, second.getPublicKey()));
	}

	@Test
	void anIdempotentReplayKeepsTheOriginalCreatingKeyAndAnotherKeyGetsItsOwnSession() throws Exception {
		Merchant m = newMerchant();
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey other = keys.saveAndFlush(ApiKey.create(m.tenant().getId(), "other", Set.of(ApiKeyScope.TRANSACTIONS_CREATE),
				null, g.prefix(), g.hash(), Set.of(), new ApiKeySecrets().generatePublicKey()));

		JsonNode original = createSession(m.apiKey(), "pk-replay-1", m);
		JsonNode sameKeyReplay = createSession(m.apiKey(), "pk-replay-1", m);
		JsonNode otherKeyReplay = createSession(g.secret(), "pk-replay-1", m);

		assertThat(sameKeyReplay.get("token").asString()).isEqualTo(original.get("token").asString());
		// T26: idempotency is scoped per API key, so another key of the tenant is NOT a replay: its own session.
		assertThat(otherKeyReplay.get("token").asString()).isNotEqualTo(original.get("token").asString());
		// The key is part of the stored session: no replay recomputes or changes it.
		assertThat(stored(original).getApiKeyId()).isEqualTo(m.key().getId());
		assertThat(stored(otherKeyReplay).getApiKeyId()).isEqualTo(other.getId());
		assertThat(sessions.findAll().stream().filter(s -> s.getTenantId().equals(m.tenant().getId())).count()).isEqualTo(2);
		String token = original.get("token").asString();
		Endpoint get = ENDPOINTS.get(0);
		send(get, token, m.publicKey()).andExpect(status().isOk());
		assertGeneric401(get, "other key is not the creator", send(get, token, other.getPublicKey()));
		send(get, otherKeyReplay.get("token").asString(), other.getPublicKey()).andExpect(status().isOk());
	}

	// ---- preflight and logs ----

	@Test
	void preflightAllowsThePublicKeyHeaderWithoutAnyTokenOrTenant() throws Exception {
		for (String path : List.of(SESSION, PAY, RESULT)) {
			MockHttpServletResponse response = mvc.perform(options(path).header("Origin", SHOP)
					.header("Access-Control-Request-Method", "POST")
					.header("Access-Control-Request-Headers", "x-checkout-token,x-public-key,content-type"))
					.andExpect(status().isNoContent()).andReturn().getResponse();
			assertThat(response.getHeader("Access-Control-Allow-Headers")).contains("X-Public-Key")
					.contains("X-Checkout-Token").contains("Content-Type");
			assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(SHOP);
		}
	}

	@Test
	void noSecretOrTokenEverReachesTheLogsAndTheSecretIsNeverEchoed() throws Exception {
		Merchant m = newMerchant();
		Seeded s = seedOpenSession(m, "15.00");
		List<String> sensitive = new ArrayList<>(List.of(s.token(), m.apiKey(), ApiKeySecrets.hash(m.apiKey()),
				ApiKeySecrets.hash(s.token())));

		for (Endpoint e : ENDPOINTS) {
			send(e, s.token(), m.publicKey());
			send(e, s.token(), UNKNOWN_PUBLIC_KEY);
			send(e, "chk_bad", m.publicKey());
		}
		JsonNode created = createSession(m.apiKey(), null, m);
		sensitive.add(created.get("token").asString());

		for (ILoggingEvent event : logs.list) {
			String line = event.getFormattedMessage() + " " + String.valueOf(event.getThrowableProxy());
			for (String secret : sensitive) {
				assertThat(line).as("log line leaked a secret or token").doesNotContain(secret);
			}
		}
	}
}
