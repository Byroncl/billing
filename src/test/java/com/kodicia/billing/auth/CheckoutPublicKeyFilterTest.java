package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The public key half of the widget authentication, at filter level (no Spring context): every way the key can be
 * wrong answers the SAME generic 401 as a bad token (status, headers and body byte for byte), the lookup is by exact
 * value, and a database failure in the lookup fails closed with 503.
 */
class CheckoutPublicKeyFilterTest {

	static final String PATH = "/api/v1/checkout/session";
	static final String TOKEN = "chk_public-key-test-token";
	static final String PUBLIC_KEY = "kod_pk_filterMatrixKey0000001";
	static final String SHOP = "https://shop.example.com";
	static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");
	static final Long TENANT = 7L;
	static final Long API_KEY = 5L;

	private final Map<String, CheckoutSessionAccess> byHash = new HashMap<>();
	private final FakePublicKeys keys = new FakePublicKeys();
	private PublicKeyLookup keyLookup = keys;
	private boolean keyLookupRegistered = true;
	private final List<String> originChecks = new ArrayList<>();

	@BeforeEach
	void setUp() {
		byHash.clear();
		keys.clear();
		keyLookup = keys;
		keyLookupRegistered = true;
		originChecks.clear();
		session(CheckoutSessionAccess.State.OPEN, NOW.plus(Duration.ofMinutes(10)), API_KEY);
		keys.register(PUBLIC_KEY, API_KEY, TENANT);
	}

	private CheckoutTokenFilter filter() {
		CheckoutSessionLookup lookup = hash -> Optional.ofNullable(byHash.get(hash));
		CheckoutOriginPolicy policy = (tenantId, origin) -> {
			originChecks.add(origin);
			return tenantId.equals(TENANT) && SHOP.equalsIgnoreCase(origin);
		};
		Map<String, Object> beans = new HashMap<>(Map.of("lookup", lookup, "policy", policy));
		if (keyLookupRegistered) {
			beans.put("publicKeys", keyLookup);
		}
		StaticListableBeanFactory factory = new StaticListableBeanFactory(beans);
		return new CheckoutTokenFilter(factory.getBeanProvider(CheckoutSessionLookup.class),
				factory.getBeanProvider(PublicKeyLookup.class), factory.getBeanProvider(CheckoutOriginPolicy.class),
				Duration.ofMinutes(30), Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private void session(CheckoutSessionAccess.State state, Instant expiresAt, Long apiKeyId) {
		byHash.put(ApiKeySecrets.hash(TOKEN), new CheckoutSessionAccess(1L, UUID.randomUUID(), TENANT, state,
				expiresAt, null, apiKeyId));
	}

	/** Everything a client can observe about an answer. */
	record Snapshot(int status, Map<String, List<String>> headers, String body, boolean passed) {
	}

	private Snapshot call(String token, String... publicKeyValues) throws Exception {
		return callFrom(token, null, publicKeyValues);
	}

	private Snapshot callFrom(String token, String origin, String... publicKeyValues) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", PATH);
		if (token != null) {
			request.addHeader(CheckoutTokenFilter.HEADER, token);
		}
		for (String value : publicKeyValues) {
			request.addHeader(CheckoutTokenFilter.PUBLIC_KEY_HEADER, value);
		}
		if (origin != null) {
			request.addHeader("Origin", origin);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter().doFilter(request, response, chain);
		Map<String, List<String>> headers = new TreeMap<>();
		for (String name : response.getHeaderNames()) {
			headers.put(name, response.getHeaders(name));
		}
		return new Snapshot(response.getStatus(), headers, response.getContentAsString(), chain.getRequest() != null);
	}

	/** What a bad TOKEN answers: the reference every public key failure must be indistinguishable from. */
	private Snapshot badToken() throws Exception {
		Snapshot s = call("chk_not-a-session", PUBLIC_KEY);
		assertThat(s.status()).isEqualTo(401);
		assertThat(s.passed()).isFalse();
		assertThat(s.body()).contains(CheckoutTokenFilter.UNAUTHORIZED);
		return s;
	}

	private void assertGeneric401(Snapshot actual) throws Exception {
		assertThat(actual).isEqualTo(badToken());
		assertThat(actual.body()).doesNotContain(TOKEN).doesNotContain(PUBLIC_KEY);
	}

	@Test
	void validTokenAndPublicKeyPass() throws Exception {
		Snapshot ok = call(TOKEN, PUBLIC_KEY);
		assertThat(ok.passed()).isTrue();
		assertThat(ok.status()).isEqualTo(200);
		assertThat(keys.lookups).containsExactly(PUBLIC_KEY);
	}

	@Test
	void everyPublicKeyFailureIsTheSameGeneric401AsABadToken() throws Exception {
		Map<String, Snapshot> failures = new java.util.LinkedHashMap<>();
		failures.put("missing header", call(TOKEN));
		failures.put("blank header", call(TOKEN, "  "));
		failures.put("empty header", call(TOKEN, ""));
		failures.put("malformed", call(TOKEN, "not-a-public-key"));
		failures.put("unknown well-formed", call(TOKEN, "kod_pk_unknownUnknownUnknown00"));
		failures.put("secret key sent as public key", call(TOKEN, "kod_" + "x".repeat(43)));
		failures.put("different case", call(TOKEN, PUBLIC_KEY.toUpperCase()));
		failures.put("prefix of the key", call(TOKEN, PUBLIC_KEY.substring(0, PUBLIC_KEY.length() - 1)));
		failures.put("key plus suffix", call(TOKEN, PUBLIC_KEY + "x"));
		failures.put("too long", call(TOKEN, "k".repeat(CheckoutTokenFilter.MAX_PUBLIC_KEY_LENGTH + 1)));
		failures.put("repeated header", call(TOKEN, PUBLIC_KEY, PUBLIC_KEY));

		keys.register("kod_pk_otherTenantsKey00000001", 99L, 8L);
		failures.put("key of another tenant", call(TOKEN, "kod_pk_otherTenantsKey00000001"));
		keys.register("kod_pk_sameTenantOtherKey00001", API_KEY + 1, TENANT);
		failures.put("key that did not create the session", call(TOKEN, "kod_pk_sameTenantOtherKey00001"));
		keys.byKey.put("kod_pk_mismatchedTenantKey0001", new PublicKeyAccess(API_KEY, 8L, true, null, true));
		failures.put("same key id but another tenant", call(TOKEN, "kod_pk_mismatchedTenantKey0001"));

		keys.byKey.put(PUBLIC_KEY, new PublicKeyAccess(API_KEY, TENANT, false, null, true));
		failures.put("deactivated key", call(TOKEN, PUBLIC_KEY));
		keys.byKey.put(PUBLIC_KEY, new PublicKeyAccess(API_KEY, TENANT, true, NOW.minusSeconds(1), true));
		failures.put("expired key", call(TOKEN, PUBLIC_KEY));
		keys.byKey.put(PUBLIC_KEY, new PublicKeyAccess(API_KEY, TENANT, true, NOW, true));
		failures.put("key expiring exactly now", call(TOKEN, PUBLIC_KEY));
		keys.byKey.put(PUBLIC_KEY, new PublicKeyAccess(API_KEY, TENANT, true, null, false));
		failures.put("blocked or inactive tenant", call(TOKEN, PUBLIC_KEY));

		keys.register(PUBLIC_KEY, API_KEY, TENANT);
		session(CheckoutSessionAccess.State.OPEN, NOW.plus(Duration.ofMinutes(10)), null);
		failures.put("session without a creating key", call(TOKEN, PUBLIC_KEY));

		Snapshot reference = badToken();
		failures.forEach((name, actual) -> assertThat(actual).as(name).isEqualTo(reference));
		failures.values().forEach(actual -> assertThat(actual.passed()).isFalse());
		assertThat(reference.status()).isEqualTo(401);
		assertThat(reference.headers()).containsOnlyKeys("Content-Type");
	}

	@Test
	void anAbsentPublicKeyLookupRejectsEverythingFailClosed() throws Exception {
		keyLookupRegistered = false;
		assertGeneric401(call(TOKEN, PUBLIC_KEY));
	}

	@Test
	void missingOrOversizedHeadersNeverReachTheDatabase() throws Exception {
		call(TOKEN);
		call(TOKEN, " ");
		call(TOKEN, "k".repeat(CheckoutTokenFilter.MAX_PUBLIC_KEY_LENGTH + 1));
		call(TOKEN, PUBLIC_KEY, PUBLIC_KEY);
		assertThat(keys.lookups).isEmpty();
	}

	@Test
	void theLookupGetsTheExactHeaderValue() throws Exception {
		call(TOKEN, PUBLIC_KEY);
		call(TOKEN, PUBLIC_KEY.toUpperCase());
		assertThat(keys.lookups).containsExactly(PUBLIC_KEY, PUBLIC_KEY.toUpperCase());
	}

	@Test
	void aBadTokenNeverTriggersAPublicKeyLookup() throws Exception {
		call("chk_not-a-session", PUBLIC_KEY);
		assertThat(keys.lookups).isEmpty();
	}

	@Test
	void theKeyIsCheckedBeforeOriginAndSessionStateSoNothingElseLeaks() throws Exception {
		// Foreign origin and an expired session together with a wrong key: still the generic 401, no CORS, no probe.
		session(CheckoutSessionAccess.State.OPEN, NOW.minusSeconds(60), API_KEY);
		Snapshot wrong = callFrom(TOKEN, "https://evil.example.net", "kod_pk_unknownUnknownUnknown00");
		assertThat(wrong).isEqualTo(badToken());
		assertThat(originChecks).isEmpty();
		assertThat(wrong.headers()).doesNotContainKeys("Access-Control-Allow-Origin", "Vary");
	}

	@Test
	void aMatchingKeyStillLetsOriginAndStateRulesApply() throws Exception {
		assertThat(callFrom(TOKEN, "https://evil.example.net", PUBLIC_KEY).status()).isEqualTo(403);
		Snapshot allowed = callFrom(TOKEN, SHOP, PUBLIC_KEY);
		assertThat(allowed.passed()).isTrue();
		assertThat(allowed.headers().get("Access-Control-Allow-Origin")).containsExactly(SHOP);
		session(CheckoutSessionAccess.State.OPEN, NOW.minusSeconds(1), API_KEY);
		assertThat(call(TOKEN, PUBLIC_KEY).status()).isEqualTo(410);
	}

	@Test
	void aConnectionFailureInTheKeyLookupIs503WithRetryAfterAndNeverAPassThrough() throws Exception {
		keyLookup = key -> {
			throw new CannotGetJdbcConnectionException("jdbc:postgresql://secret-host:5432/db password=hunter2",
					new SQLException("down", "08001"));
		};
		Snapshot s = callFrom(TOKEN, SHOP, PUBLIC_KEY);
		assertThat(s.status()).isEqualTo(503);
		assertThat(s.passed()).isFalse();
		assertThat(s.headers().get("Retry-After")).containsExactly("5");
		assertThat(s.headers()).doesNotContainKeys("Access-Control-Allow-Origin", "Vary");
		assertThat(s.body()).doesNotContain("hunter2").doesNotContain("secret-host").doesNotContain("jdbc");
		assertThat(originChecks).isEmpty();
	}

	@Test
	void aNonConnectionFailureInTheKeyLookupIsRethrownNeverA401() {
		keyLookup = key -> {
			throw new IllegalStateException("bug");
		};
		assertThatThrownBy(() -> call(TOKEN, PUBLIC_KEY)).isInstanceOf(IllegalStateException.class)
				.hasMessage("bug");
	}

	@Test
	void usabilityRulesOfAPublicKeyAccess() {
		assertThat(new PublicKeyAccess(1L, 2L, true, null, true).isUsableAt(NOW)).isTrue();
		assertThat(new PublicKeyAccess(1L, 2L, true, NOW.plusSeconds(1), true).isUsableAt(NOW)).isTrue();
		assertThat(new PublicKeyAccess(1L, 2L, true, NOW, true).isUsableAt(NOW)).isFalse();
		assertThat(new PublicKeyAccess(1L, 2L, false, null, true).isUsableAt(NOW)).isFalse();
		assertThat(new PublicKeyAccess(1L, 2L, true, null, false).isUsableAt(NOW)).isFalse();
	}
}
