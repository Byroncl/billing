package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.service.IdempotencyKeyCleanup;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Idempotency-Key on POST /api/v1/merchant/checkout-sessions (rolled back per test; races live in a committed test). */
@ExtendWith(OutputCaptureExtension.class)
public class IdempotencyKeyApiTest extends TransactionsTestSupport {

	static final String IDEM = "Idempotency-Key";
	static final String REPLAYED = "Idempotent-Replayed";
	static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	IdempotencyKeyCleanup cleanup;
	@Autowired
	jakarta.persistence.EntityManager entityManager;

	private Merchant creator() {
		return merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
	}

	private static String body(String code, String amount) {
		return "{\"externalId\":\"user-42\",\"amount\":" + amount + ",\"gatewayCode\":\"" + code + "\"}";
	}

	private MockHttpServletRequestBuilder request(Merchant m, String key, String body) {
		MockHttpServletRequestBuilder b = post(SESSIONS).header(KEY_HEADER, m.apiKey())
				.contentType(MediaType.APPLICATION_JSON).content(body);
		return key == null ? b : b.header(IDEM, key);
	}

	private ResultActions create(Merchant m, String key, String body) throws Exception {
		return mvc.perform(request(m, key, body));
	}

	private static JsonNode json(MvcResult r) throws Exception {
		return JSON.readTree(r.getResponse().getContentAsString());
	}

	@Test
	void replayReturnsTheOriginalResponseAndTokenWithTheReplayedHeader() throws Exception {
		Merchant m = creator();
		String body = "{\"externalId\":\"user-42\",\"amount\":19.5,\"description\":\"Pro\",\"gatewayCode\":\""
				+ m.code() + "\",\"metadata\":{\"plan\":\"pro\",\"nested\":{\"a\":[1,2]}},\"expiresInSeconds\":600}";
		MvcResult first = create(m, "key-1", body).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED)).andReturn();
		MvcResult second = create(m, "key-1", body).andExpect(status().isCreated())
				.andExpect(header().string(REPLAYED, "true"))
				.andExpect(header().string("Location", first.getResponse().getHeader("Location"))).andReturn();

		JsonNode a = json(first);
		JsonNode b = json(second);
		assertThat(b.get("token").asString()).isEqualTo(a.get("token").asString());
		assertThat(b).isEqualTo(a);
		assertThat(sessions.count()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isEqualTo(1);
	}

	@Test
	void theReplayedTokenStillWorksAsTheSessionToken() throws Exception {
		Merchant m = creator();
		String token = json(create(m, "key-2", body(m.code(), "10")).andReturn()).get("token").asString();
		String replayed = json(create(m, "key-2", body(m.code(), "10")).andReturn()).get("token").asString();
		assertThat(replayed).isEqualTo(token);
		assertThat(sessions.findByTokenHash(com.kodicia.billing.apikeys.service.ApiKeySecrets.hash(replayed)))
				.isPresent();
	}

	@Test
	void keyOrderWhitespaceAndAmountScaleDoNotChangeTheCanonicalBody() throws Exception {
		Merchant m = creator();
		create(m, "key-3", "{\"externalId\":\"o-1\",\"amount\":10,\"gatewayCode\":\"" + m.code()
				+ "\",\"metadata\":{\"a\":1,\"b\":{\"x\":true,\"y\":null}}}").andExpect(status().isCreated());
		create(m, "key-3", "{\n  \"metadata\" : { \"b\" : {\"y\":null, \"x\":true}, \"a\":1 },\n  \"gatewayCode\":\""
				+ m.code() + "\", \"amount\": 10.00 ,\"externalId\":\"o-1\" }").andExpect(status().isCreated())
				.andExpect(header().string(REPLAYED, "true"));
		assertThat(sessions.count()).isEqualTo(1);
	}

	@Test
	void anyValueChangeWithTheSameKeyIs422AndCreatesNothing() throws Exception {
		Merchant m = creator();
		String base = "{\"externalId\":\"o-1\",\"amount\":10,\"description\":\"d\",\"gatewayCode\":\"" + m.code()
				+ "\",\"metadata\":{\"k\":\"v\"}}";
		create(m, "key-4", base).andExpect(status().isCreated());
		List<String> variants = List.of(base.replace("\"o-1\"", "\"o-2\""), base.replace("\"amount\":10", "\"amount\":11"),
				base.replace("\"d\"", "\"e\""), base.replace("\"k\":\"v\"", "\"k\":\"w\""),
				base.replace(",\"metadata\":{\"k\":\"v\"}", ""), base.replace("\"description\":\"d\",", ""),
				base.replace("\"gatewayCode\":\"" + m.code() + "\"", "\"gatewayCode\":\"OTHER\""),
				base.replace("\"amount\":10,", "\"amount\":10,\"expiresInSeconds\":3000,"));
		for (String variant : variants) {
			create(m, "key-4", variant).andExpect(status().isUnprocessableEntity())
					.andExpect(header().doesNotExist(REPLAYED))
					.andExpect(jsonPath("$.status").value(422)).andExpect(jsonPath("$.detail").isString());
		}
		assertThat(sessions.count()).isEqualTo(1);
	}

	@Test
	void sameKeyOnDifferentTenantsIsIndependent() throws Exception {
		Merchant a = creator();
		Merchant b = creator();
		String tokenA = json(create(a, "shared", body(a.code(), "10")).andExpect(status().isCreated()).andReturn())
				.get("token").asString();
		MvcResult rb = create(b, "shared", body(b.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED)).andReturn();
		assertThat(json(rb).get("token").asString()).isNotEqualTo(tokenA);
		// A different body for B's key is judged against B's own record only.
		create(b, "shared", body(b.code(), "10")).andExpect(header().string(REPLAYED, "true"));
		create(a, "shared", body(a.code(), "10")).andExpect(header().string(REPLAYED, "true"));
		assertThat(sessions.count()).isEqualTo(2);
	}

	private Merchant second(Merchant m) {
		return siblingKey(m, ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
	}

	@Test
	void theSameKeyFromTwoApiKeysOfOneTenantCreatesTwoIndependentSessions() throws Exception {
		Merchant a = creator();
		Merchant b = second(a);
		MvcResult ra = create(a, "shared", body(a.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED)).andReturn();
		MvcResult rb = create(b, "shared", body(b.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED)).andReturn();

		assertThat(json(rb).get("token").asString()).isNotEqualTo(json(ra).get("token").asString());
		assertThat(json(rb).get("publicId").asString()).isNotEqualTo(json(ra).get("publicId").asString());
		assertThat(sessions.count()).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isEqualTo(2);
		assertThat(jdbc.queryForList("select api_key_id from idempotency_keys", Long.class))
				.containsExactlyInAnyOrder(a.key().getId(), b.key().getId());
		// Each session remembers its own creating key.
		assertThat(jdbc.queryForObject("select api_key_id from checkout_sessions where public_id = ?", Long.class,
				java.util.UUID.fromString(json(rb).get("publicId").asString()))).isEqualTo(b.key().getId());
	}

	@Test
	void aReplayOnlyMatchesTheSameApiKey() throws Exception {
		Merchant a = creator();
		Merchant b = second(a);
		JsonNode originalA = json(create(a, "shared", body(a.code(), "10")).andReturn());
		JsonNode originalB = json(create(b, "shared", body(b.code(), "10")).andReturn());

		// B replays B's own session, never A's; and A, after B used the same string, still gets A's original.
		JsonNode replayB = json(create(b, "shared", body(b.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().string(REPLAYED, "true")).andReturn());
		JsonNode replayA = json(create(a, "shared", body(a.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().string(REPLAYED, "true")).andReturn());
		assertThat(replayB.get("token").asString()).isEqualTo(originalB.get("token").asString());
		assertThat(replayB.get("publicId").asString()).isEqualTo(originalB.get("publicId").asString());
		assertThat(replayA.get("token").asString()).isEqualTo(originalA.get("token").asString());
		assertThat(replayA.get("publicId").asString()).isEqualTo(originalA.get("publicId").asString());
		assertThat(sessions.count()).isEqualTo(2);
	}

	@Test
	void theBodyMismatchIsJudgedPerApiKey() throws Exception {
		Merchant a = creator();
		Merchant b = second(a);
		create(a, "shared", body(a.code(), "10")).andExpect(status().isCreated());
		// Another key may use the same string with ANY body: it is a fresh key for it, not a 422.
		create(b, "shared", body(b.code(), "99")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED));
		// Within one key the 422 still applies, against that key's own record.
		create(b, "shared", body(b.code(), "10")).andExpect(status().isUnprocessableEntity());
		create(a, "shared", body(a.code(), "99")).andExpect(status().isUnprocessableEntity());
		create(a, "shared", body(a.code(), "10")).andExpect(header().string(REPLAYED, "true"));
		create(b, "shared", body(b.code(), "99")).andExpect(header().string(REPLAYED, "true"));
		assertThat(sessions.count()).isEqualTo(2);
	}

	@Test
	void expiryOfOneApiKeysRecordDoesNotTouchTheOthers() throws Exception {
		Merchant a = creator();
		Merchant b = second(a);
		String tokenA = json(create(a, "shared", body(a.code(), "10")).andReturn()).get("token").asString();
		String tokenB = json(create(b, "shared", body(b.code(), "10")).andReturn()).get("token").asString();
		jdbc.update("update idempotency_keys set expires_at = ? where api_key_id = ?",
				Timestamp.from(Instant.now().minusSeconds(5)), a.key().getId());

		// A's expired record is absent (new session), B's live one still replays.
		MvcResult freshA = create(a, "shared", body(a.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED)).andReturn();
		assertThat(json(freshA).get("token").asString()).isNotEqualTo(tokenA);
		MvcResult replayB = create(b, "shared", body(b.code(), "10")).andExpect(header().string(REPLAYED, "true"))
				.andReturn();
		assertThat(json(replayB).get("token").asString()).isEqualTo(tokenB);
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isEqualTo(2);
	}

	@Test
	void theKeyRowStoresTheCreatingApiKeyAndTheDatabaseRejectsASecondRowForTheSamePair() throws Exception {
		Merchant a = creator();
		create(a, "dup", body(a.code(), "10")).andExpect(status().isCreated());
		Long sessionId = jdbc.queryForObject("select id from checkout_sessions", Long.class);
		assertThat(jdbc.queryForObject("select api_key_id from idempotency_keys where idem_key = 'dup'", Long.class))
				.isEqualTo(a.key().getId());
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
				"insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, checkout_session_id, "
						+ "token_encrypted, created_at, expires_at) values (?, ?, 'dup', ?, ?, 'x', ?, ?)",
				a.tenant().getId(), a.key().getId(), "0".repeat(64), sessionId, Timestamp.from(Instant.now()),
				Timestamp.from(Instant.now().plusSeconds(60))))
				.isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
	}

	@Test
	void withoutTheHeaderASecondKeyChangesNothing() throws Exception {
		Merchant a = creator();
		Merchant b = second(a);
		create(a, null, body(a.code(), "10")).andExpect(status().isCreated()).andExpect(header().doesNotExist(REPLAYED));
		create(b, null, body(b.code(), "10")).andExpect(status().isCreated()).andExpect(header().doesNotExist(REPLAYED));
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isZero();
	}

	@Test
	void anExpiredKeyIsTreatedAsAbsentAndItsRowIsReplaced() throws Exception {
		Merchant m = creator();
		String first = json(create(m, "key-5", body(m.code(), "10")).andReturn()).get("token").asString();
		jdbc.update("update idempotency_keys set expires_at = ?", Timestamp.from(Instant.now().minusSeconds(5)));

		// Even with a different body: the old key no longer exists.
		MvcResult again = create(m, "key-5", body(m.code(), "12")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED)).andReturn();
		assertThat(json(again).get("token").asString()).isNotEqualTo(first);
		assertThat(sessions.count()).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select expires_at > ? from idempotency_keys", Boolean.class,
				Timestamp.from(Instant.now()))).isTrue();
		// And the fresh key replays.
		create(m, "key-5", body(m.code(), "12")).andExpect(header().string(REPLAYED, "true"));
	}

	@Test
	void keyIsRetainedForTheConfiguredTtl() throws Exception {
		Merchant m = creator();
		create(m, "key-6", body(m.code(), "10")).andExpect(status().isCreated());
		Instant created = jdbc.queryForObject("select created_at from idempotency_keys", Timestamp.class).toInstant();
		Instant expires = jdbc.queryForObject("select expires_at from idempotency_keys", Timestamp.class).toInstant();
		assertThat(Duration.between(created, expires)).isEqualTo(Duration.ofHours(24));
	}

	@Test
	void cleanupRemovesOnlyExpiredKeys() throws Exception {
		Merchant m = creator();
		create(m, "old-1", body(m.code(), "10")).andExpect(status().isCreated());
		create(m, "old-2", body(m.code(), "11")).andExpect(status().isCreated());
		create(m, "live", body(m.code(), "12")).andExpect(status().isCreated());
		jdbc.update("update idempotency_keys set expires_at = ? where idem_key like 'old-%'",
				Timestamp.from(Instant.now().minusSeconds(1)));

		assertThat(cleanup.deleteExpired()).isEqualTo(2);
		assertThat(jdbc.queryForList("select idem_key from idempotency_keys", String.class)).containsExactly("live");
		assertThat(cleanup.deleteExpired()).isZero();
		// The sessions themselves are untouched.
		assertThat(sessions.count()).isEqualTo(3);
	}

	@Test
	void theTokenIsStoredOnlyEncryptedAtRest() throws Exception {
		Merchant m = creator();
		String token = json(create(m, "key-7", body(m.code(), "10")).andReturn()).get("token").asString();
		Map<String, Object> row = jdbc.queryForMap(
				"select request_hash, token_encrypted, idem_key from idempotency_keys");
		assertThat((String) row.get("token_encrypted")).isNotEqualTo(token).doesNotContain(token);
		assertThat(cipher.decrypt((String) row.get("token_encrypted"))).isEqualTo(token);
		assertThat((String) row.get("request_hash")).matches("[0-9a-f]{64}").doesNotContain(token);
		assertThat(row.get("idem_key")).isEqualTo("key-7");
	}

	@Test
	void replayingARecordWhoseTokenIsUnderAnUnknownKeyIdAnswersAFixed503NeverA500(CapturedOutput output) throws Exception {
		Merchant m = creator();
		create(m, "key-unknown", body(m.code(), "10")).andExpect(status().isCreated());
		jdbc.update("update idempotency_keys set token_encrypted = ? where idem_key = 'key-unknown'",
				com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("chk_SENTINELUNKNOWNTOKEN"));
		entityManager.clear();

		String response = create(m, "key-unknown", body(m.code(), "10")).andExpect(status().isServiceUnavailable())
				.andReturn().getResponse().getContentAsString();

		assertThat(response).contains("temporarily unavailable").doesNotContain("SENTINELUNKNOWN").doesNotContain("k7");
		assertThat(output.getAll()).doesNotContain("SENTINELUNKNOWNTOKEN");
	}

	@Test
	void noTokenIsEverLogged(CapturedOutput output) throws Exception {
		Merchant m = creator();
		String token = json(create(m, "key-8", body(m.code(), "10")).andReturn()).get("token").asString();
		create(m, "key-8", body(m.code(), "10")).andExpect(header().string(REPLAYED, "true"));
		create(m, "key-8", body(m.code(), "99")).andExpect(status().isUnprocessableEntity());
		assertThat(output.getAll()).doesNotContain(token);
	}

	@Test
	void invalidKeysAreRejectedWith400ProblemDetail() throws Exception {
		Merchant m = creator();
		for (String bad : List.of("", "has space", "a/b", "dot.dot", "ключ", "x".repeat(129), "a,b")) {
			create(m, bad, body(m.code(), "10")).andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.status").value(400)).andExpect(jsonPath("$.detail").isString());
		}
		assertThat(sessions.count()).isZero();
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isZero();
	}

	@Test
	void boundaryKeysAreAccepted() throws Exception {
		Merchant m = creator();
		create(m, "x".repeat(128), body(m.code(), "10")).andExpect(status().isCreated());
		create(m, "A", body(m.code(), "10")).andExpect(status().isCreated());
		create(m, "_-Az09_-", body(m.code(), "10")).andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isEqualTo(3);
	}

	@Test
	void withoutTheHeaderNothingChanges() throws Exception {
		Merchant m = creator();
		create(m, null, body(m.code(), "10")).andExpect(status().isCreated()).andExpect(header().doesNotExist(REPLAYED));
		create(m, null, body(m.code(), "10")).andExpect(status().isCreated()).andExpect(header().doesNotExist(REPLAYED));
		assertThat(sessions.count()).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isZero();
	}

	@Test
	void aFailedCreationLeavesNoKeyAndTheSameKeyCanBeRetried() throws Exception {
		Merchant m = creator();
		setLimits(m, "15", null, null);
		create(m, "key-9", body(m.code(), "10")).andExpect(status().isCreated());
		// Second distinct key breaks the max transaction amount: 422 and no key row for it.
		create(m, "key-10", body(m.code(), "20")).andExpect(status().isUnprocessableEntity());
		assertThat(jdbc.queryForList("select idem_key from idempotency_keys", String.class)).containsExactly("key-9");

		// The limit is raised: the failed key is usable now (nothing was recorded).
		jdbc.update("update tenant_limits set max_transaction_amount = 50 where tenant_id = ?", m.tenant().getId());
		create(m, "key-10", body(m.code(), "20")).andExpect(status().isCreated())
				.andExpect(header().doesNotExist(REPLAYED));
		assertThat(sessions.count()).isEqualTo(2);
	}

	@Test
	void unavailableGatewayWithAKeyIs409AndRecordsNothing() throws Exception {
		Merchant m = creator();
		create(m, "key-11", body("NOPE", "10")).andExpect(status().isConflict());
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isZero();
	}

	@Test
	void aReplayDoesNotRerunLimitsOrGatewayChecks() throws Exception {
		Merchant m = creator();
		setLimits(m, "15", null, null);
		String token = json(create(m, "key-12", body(m.code(), "10")).andExpect(status().isCreated()).andReturn())
				.get("token").asString();
		// The limit now rejects this amount and the gateway is disabled: a fresh create would fail, the replay not.
		jdbc.update("update tenant_limits set max_transaction_amount = 5 where tenant_id = ?", m.tenant().getId());
		m.tenantGateway().disable();
		tenantGateways.saveAndFlush(m.tenantGateway());
		create(m, null, body(m.code(), "10")).andExpect(status().is4xxClientError());

		MvcResult replay = create(m, "key-12", body(m.code(), "10")).andExpect(status().isCreated())
				.andExpect(header().string(REPLAYED, "true")).andReturn();
		assertThat(json(replay).get("token").asString()).isEqualTo(token);
		assertThat(sessions.count()).isEqualTo(1);
	}

	@Test
	void theReplayBodyIsTheOriginalOneEvenAfterTheSessionChanged() throws Exception {
		Merchant m = creator();
		JsonNode original = json(create(m, "key-13", body(m.code(), "10")).andReturn());
		jdbc.update("update checkout_sessions set status = 'COMPLETED'");
		JsonNode replay = json(create(m, "key-13", body(m.code(), "10")).andExpect(status().isCreated()).andReturn());
		assertThat(replay.get("status").asString()).isEqualTo("OPEN");
		assertThat(replay).isEqualTo(original);
	}

	@Test
	void validationErrorsStillWinOverAnUnusedKey() throws Exception {
		Merchant m = creator();
		create(m, "key-14", "{\"externalId\":\"\",\"amount\":10,\"gatewayCode\":\"" + m.code() + "\"}")
				.andExpect(status().isBadRequest());
		assertThat(jdbc.queryForObject("select count(*) from idempotency_keys", Integer.class)).isZero();
	}
}
