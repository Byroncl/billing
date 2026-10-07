package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The one narrow exception of {@link CheckoutTokenFilter}: {@code GET /api/v1/checkout/session/result} accepts a
 * COMPLETED session inside the result window. Everything else about a COMPLETED session stays 410.
 */
class CheckoutResultAccessTest {

	static final String RESULT = "/api/v1/checkout/session/result";
	static final String TOKEN = "chk_result-secret-token";
	static final String SHOP = "https://shop.example.com";
	static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");
	static final Duration WINDOW = Duration.ofMinutes(30);

	private final Map<String, CheckoutSessionAccess> byHash = new HashMap<>();
	private CheckoutTokenFilter filter;

	@BeforeEach
	void setUp() {
		byHash.clear();
		filter = filterWith(WINDOW);
	}

	private CheckoutTokenFilter filterWith(Duration window) {
		CheckoutSessionLookup lookup = hash -> Optional.ofNullable(byHash.get(hash));
		CheckoutOriginPolicy policy = (tenantId, origin) -> tenantId == 7L && SHOP.equalsIgnoreCase(origin);
		StaticListableBeanFactory beans = new StaticListableBeanFactory(Map.of("lookup", lookup, "policy", policy));
		return new CheckoutTokenFilter(beans.getBeanProvider(CheckoutSessionLookup.class),
				beans.getBeanProvider(CheckoutOriginPolicy.class), window, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private CheckoutSessionAccess session(CheckoutSessionAccess.State state, Instant expiresAt, Instant completedAt) {
		CheckoutSessionAccess s = new CheckoutSessionAccess(1L, UUID.randomUUID(), 7L, state, expiresAt, completedAt);
		byHash.put(ApiKeySecrets.hash(TOKEN), s);
		return s;
	}

	private CheckoutSessionAccess completed(Duration ago) {
		return session(CheckoutSessionAccess.State.COMPLETED, NOW.plus(Duration.ofMinutes(5)), NOW.minus(ago));
	}

	record Outcome(int status, boolean chainCalled, MockHttpServletResponse response, MockHttpServletRequest request) {
	}

	private Outcome run(String method, String uri, String token, String origin) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		if (token != null) {
			request.addHeader(CheckoutTokenFilter.HEADER, token);
		}
		if (origin != null) {
			request.addHeader("Origin", origin);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		return new Outcome(response.getStatus(), chain.getRequest() != null, response, request);
	}

	private Outcome get(String uri) throws Exception {
		return run("GET", uri, TOKEN, null);
	}

	// ---- the window ----

	@Test
	void completedSessionInsideTheWindowPassesOnTheResultPath() throws Exception {
		CheckoutSessionAccess s = completed(Duration.ofMinutes(10));
		Outcome o = get(RESULT);
		assertThat(o.chainCalled()).isTrue();
		assertThat(o.status()).isEqualTo(200);
		assertThat(o.request().getAttribute(CheckoutContext.ATTRIBUTE)).isEqualTo(s);
	}

	@Test
	void windowEndIsExclusive() throws Exception {
		completed(WINDOW.minusSeconds(1));
		assertThat(get(RESULT).chainCalled()).isTrue();
		completed(WINDOW);
		Outcome gone = get(RESULT);
		assertThat(gone.chainCalled()).isFalse();
		assertThat(gone.status()).isEqualTo(410);
		completed(WINDOW.plusSeconds(1));
		assertThat(get(RESULT).status()).isEqualTo(410);
	}

	@Test
	void completedWithoutCompletedAtIsPastTheWindow() throws Exception {
		session(CheckoutSessionAccess.State.COMPLETED, NOW.plusSeconds(60), null);
		Outcome o = get(RESULT);
		assertThat(o.chainCalled()).isFalse();
		assertThat(o.status()).isEqualTo(410);
	}

	@Test
	void completedSessionWhoseExpiryPassedInsideTheWindowStillPasses() throws Exception {
		// Paid just before expires_at: the expiry moment passes while the customer is still on the result screen.
		session(CheckoutSessionAccess.State.COMPLETED, NOW.minusSeconds(60), NOW.minusSeconds(120));
		assertThat(get(RESULT).chainCalled()).isTrue();
	}

	@Test
	void zeroOrNegativeWindowDisablesTheException() throws Exception {
		completed(Duration.ofSeconds(1));
		for (Duration w : new Duration[] { Duration.ZERO, Duration.ofMinutes(-5) }) {
			filter = filterWith(w);
			assertThat(get(RESULT).status()).isEqualTo(410);
		}
	}

	@Test
	void windowIsConfigurable() throws Exception {
		completed(Duration.ofMinutes(40));
		assertThat(get(RESULT).status()).isEqualTo(410);
		filter = filterWith(Duration.ofMinutes(45));
		assertThat(get(RESULT).chainCalled()).isTrue();
	}

	// ---- other states ----

	@Test
	void openUnexpiredSessionPassesAndOpenExpiredIs410() throws Exception {
		session(CheckoutSessionAccess.State.OPEN, NOW.plusSeconds(60), null);
		assertThat(get(RESULT).chainCalled()).isTrue();
		session(CheckoutSessionAccess.State.OPEN, NOW, null);
		assertThat(get(RESULT).status()).isEqualTo(410);
		session(CheckoutSessionAccess.State.OPEN, NOW.minusSeconds(1), null);
		assertThat(get(RESULT).status()).isEqualTo(410);
	}

	@Test
	void cancelledSessionIs410EvenWithARecentCompletedAt() throws Exception {
		session(CheckoutSessionAccess.State.CANCELLED, NOW.plusSeconds(600), NOW.minusSeconds(5));
		Outcome o = get(RESULT);
		assertThat(o.chainCalled()).isFalse();
		assertThat(o.status()).isEqualTo(410);
	}

	@Test
	void gonePayloadIsTheFixedTextWithoutSecrets() throws Exception {
		completed(Duration.ofHours(2));
		String body = get(RESULT).response().getContentAsString();
		assertThat(body).contains(CheckoutTokenFilter.GONE).doesNotContain(TOKEN);
	}

	// ---- authentication and origin still apply ----

	@Test
	void tokenIsStillRequiredOnTheResultPath() throws Exception {
		completed(Duration.ofMinutes(1));
		assertThat(run("GET", RESULT, null, null).status()).isEqualTo(401);
		assertThat(run("GET", RESULT, " ", null).status()).isEqualTo(401);
		assertThat(run("GET", RESULT, "chk_wrong", null).status()).isEqualTo(401);
		assertThat(run("GET", RESULT, "x".repeat(CheckoutTokenFilter.MAX_TOKEN_LENGTH + 1), null).status())
				.isEqualTo(401);
	}

	@Test
	void foreignOriginIs403EvenInsideTheWindowWithoutCorsHeaders() throws Exception {
		completed(Duration.ofMinutes(1));
		Outcome o = run("GET", RESULT, TOKEN, "https://evil.example.net");
		assertThat(o.status()).isEqualTo(403);
		assertThat(o.chainCalled()).isFalse();
		assertThat(o.response().getHeader("Access-Control-Allow-Origin")).isNull();
		assertThat(o.response().getHeaders("Vary")).contains("Origin");
	}

	@Test
	void allowedOriginGetsAllowOriginAndVaryOnTheResultResponse() throws Exception {
		completed(Duration.ofMinutes(1));
		Outcome o = run("GET", RESULT, TOKEN, "HTTPS://SHOP.example.com");
		assertThat(o.chainCalled()).isTrue();
		assertThat(o.response().getHeader("Access-Control-Allow-Origin")).isEqualTo(SHOP);
		assertThat(o.response().getHeaders("Vary")).contains("Origin");
		assertThat(o.response().getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	@Test
	void repeatedOriginHeadersAreRejectedOnTheResultPath() throws Exception {
		completed(Duration.ofMinutes(1));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", RESULT);
		request.addHeader(CheckoutTokenFilter.HEADER, TOKEN);
		request.addHeader("Origin", SHOP);
		request.addHeader("Origin", SHOP);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(chain.getRequest()).isNull();
	}

	// ---- the exception is exactly one path and one method ----

	@Test
	void completedSessionStaysGoneOnEveryOtherPath() throws Exception {
		completed(Duration.ofMinutes(1));
		for (String uri : new String[] { "/api/v1/checkout/session", "/api/v1/checkout/session/pay",
				"/api/v1/checkout/session/result/extra", "/api/v1/checkout/session/results",
				"/api/v1/checkout/session/resul", "/api/v1/checkout/result", "/api/v1/checkout/session/result/pay",
				"/api/v1/checkout/ping", "/api/v1/checkout", "/api/v1/checkout/session/pay/result" }) {
			Outcome o = get(uri);
			assertThat(o.chainCalled()).as(uri).isFalse();
			assertThat(o.status()).as(uri).isEqualTo(410);
		}
	}

	@Test
	void completedSessionStaysGoneForEveryOtherMethodOnTheResultPath() throws Exception {
		completed(Duration.ofMinutes(1));
		for (String method : new String[] { "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE", "get" }) {
			Outcome o = run(method, RESULT, TOKEN, null);
			assertThat(o.chainCalled()).as(method).isFalse();
			assertThat(o.status()).as(method).isEqualTo(410);
		}
	}

	@Test
	void pathVariantsOfOtherEndpointsNeverGetTheException() throws Exception {
		completed(Duration.ofMinutes(1));
		for (String uri : new String[] { "/api/v1/checkout/session/pay/../result", "/api/v1/checkout/session/./result",
				"/api/v1/checkout/session/x/../result", "/api/v1/checkout/session/result/..",
				"/api/v1/checkout/session/result/../pay", "/api/v1/checkout/session/%2e%2e/session/result",
				"/api/v1/checkout/session/pay%2f..%2fresult", "/api/v1/checkout/session/result/",
				"/api/v1//checkout/session/result", "/api/v1/checkout//session/result",
				"/api/v1/checkout/session//result", "//api/v1/checkout/session/result",
				"/API/V1/CHECKOUT/SESSION/RESULT", "/api/v1/checkout/session/Result", "/api/v1/checkout/SESSION/result",
				"/api/v1/checkout/session/%2572esult", "/api/v1/checkout/session/result%00",
				"/api/v1/checkout/session/%zz", "/api/v1/checkout/session/result%2f",
				"/api/v1/checkout/session;/result/../pay", "/api/v1/checkout/session/result;/../pay",
				"/api/v1/checkout/session/pay;/..;/result" }) {
			Outcome o = get(uri);
			assertThat(o.chainCalled()).as(uri).isFalse();
			assertThat(o.status()).as(uri).isEqualTo(410);
		}
	}

	@Test
	void pathParametersAndEncodingOfTheResultPathItselfReachTheSameEndpoint() throws Exception {
		// Spring MVC drops ";params" and percent-decodes before routing, so these ARE the result endpoint.
		completed(Duration.ofMinutes(1));
		for (String uri : new String[] { RESULT + ";x=1", RESULT + ";jsessionid=abc", "/api/v1/checkout/session/%72esult",
				"/api/v1/checkout/session;a=b/result" }) {
			assertThat(get(uri).chainCalled()).as(uri).isTrue();
		}
	}

	@Test
	void queryStringDoesNotChangeThePath() throws Exception {
		completed(Duration.ofMinutes(1));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", RESULT);
		request.setQueryString("a=/pay");
		request.addHeader(CheckoutTokenFilter.HEADER, TOKEN);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		assertThat(chain.getRequest()).isNotNull();
	}

	@Test
	void contextPathIsStrippedBeforeMatching()throws Exception {
		completed(Duration.ofMinutes(1));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app" + RESULT);
		request.setContextPath("/app");
		request.addHeader(CheckoutTokenFilter.HEADER, TOKEN);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		assertThat(chain.getRequest()).isNotNull();
	}
}
