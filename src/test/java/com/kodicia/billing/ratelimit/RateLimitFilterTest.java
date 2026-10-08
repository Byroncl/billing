package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.outbox.MutableClock;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The pre-authentication limiter at filter level: which buckets each surface charges, that a limited request never
 * reaches the chain (so never an authentication lookup), the 429 contract and the fail-open rule.
 */
class RateLimitFilterTest {

	static final Instant START = Instant.parse("2026-05-01T12:00:00Z");
	static final String DETAIL = "Too many requests. Please retry later.";
	static final String IP = "198.51.100.10";

	MutableClock clock;
	InMemoryRateLimitStats stats;
	RateLimiterRegistry registry;
	List<String> failOpenLines;
	RateLimitFilter filter;
	final SubjectHasher hasher = new SubjectHasher(null);
	final ObjectMapper json = new ObjectMapper();

	/** Tiny limits, 1 token per second everywhere: ip 50, login 3, key 4, create 2, invalid 3, wtoken 3, wip 5. */
	static Map<String, String> tiny() {
		Map<String, String> values = new LinkedHashMap<>();
		limit(values, "ip", 60, 50);
		limit(values, "login-ip", 60, 3);
		limit(values, "merchant-key", 60, 4);
		limit(values, "merchant-create-session", 60, 2);
		limit(values, "merchant-invalid-ip", 60, 3);
		limit(values, "widget-token", 60, 3);
		limit(values, "widget-ip", 60, 5);
		limit(values, "webhook-key", 60, 3);
		limit(values, "webhook-ip", 60, 5);
		limit(values, "admin-user", 6, 3);
		return values;
	}

	static void limit(Map<String, String> values, String name, int perMinute, int burst) {
		values.put("kodicia.ratelimit." + name + ".per-minute", String.valueOf(perMinute));
		values.put("kodicia.ratelimit." + name + ".burst", String.valueOf(burst));
	}

	static RateLimitProperties props(Map<String, String> values) {
		return new Binder(new MapConfigurationPropertySource(new LinkedHashMap<String, Object>(values)))
				.bindOrCreate("kodicia.ratelimit", RateLimitProperties.class);
	}

	@BeforeEach
	void setUp() {
		clock = new MutableClock(START);
		stats = new InMemoryRateLimitStats();
		registry = new RateLimiterRegistry(clock, 1_000, stats);
		failOpenLines = new ArrayList<>();
		filter = newFilter(registry, tiny());
	}

	RateLimitFilter newFilter(RateLimiterRegistry registry, Map<String, String> values) {
		return new RateLimitFilter(registry, props(values), hasher,
				new FailOpenReporter(failOpenLines::add, clock, Duration.ofMinutes(1)));
	}

	static MockHttpServletRequest request(String method, String uri, String ip) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		request.setRequestURI(uri);
		request.setRemoteAddr(ip);
		return request;
	}

	/** Result of one request through the filter. */
	record Outcome(MockHttpServletResponse response, int chainCalls) {

		boolean limited() {
			return response.getStatus() == 429;
		}
	}

	Outcome run(MockHttpServletRequest request) throws Exception {
		return run(filter, request, response -> {
		});
	}

	Outcome run(RateLimitFilter target, MockHttpServletRequest request, java.util.function.Consumer<HttpServletResponse> downstream)
			throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicInteger calls = new AtomicInteger();
		FilterChain chain = (req, res) -> {
			calls.incrementAndGet();
			downstream.accept((HttpServletResponse) res);
		};
		target.doFilter(request, response, chain);
		return new Outcome(response, calls.get());
	}

	MockHttpServletRequest merchant(String key, String ip) {
		MockHttpServletRequest request = request("GET", "/api/v1/merchant/transactions", ip);
		if (key != null) {
			request.addHeader("X-API-Key", key);
		}
		return request;
	}

	MockHttpServletRequest widget(String token, String ip) {
		MockHttpServletRequest request = request("GET", "/api/v1/checkout/session", ip);
		if (token != null) {
			request.addHeader("X-Checkout-Token", token);
		}
		return request;
	}

	private static void ok(Outcome outcome) {
		assertThat(outcome.limited()).isFalse();
		assertThat(outcome.chainCalls()).isEqualTo(1);
	}

	private static void limited(Outcome outcome) {
		assertThat(outcome.limited()).isTrue();
		assertThat(outcome.chainCalls()).isZero();
	}

	// ---------------------------------------------------------------------------------------------------- coarse

	@Test
	void everyNonExemptRequestCountsInTheCoarsePerIpBucket() throws Exception {
		for (int i = 0; i < 50; i++) {
			ok(run(request("GET", "/api/v1/unknown/x", IP)));
		}
		limited(run(request("GET", "/api/v1/unknown/x", IP)));
		limited(run(request("GET", "/anything-else", IP)));
		ok(run(request("GET", "/api/v1/unknown/x", "198.51.100.11")));
	}

	@Test
	void exemptPathsAreNeverLimitedAndNeverConsumeTheCoarseBucket() throws Exception {
		for (int i = 0; i < 200; i++) {
			ok(run(request("GET", "/actuator/health", IP)));
			ok(run(request("GET", "/actuator/health/liveness", IP)));
			ok(run(request("GET", "/v3/api-docs/merchant", IP)));
			ok(run(request("GET", "/scalar/index.html", IP)));
		}
		assertThat(registry.size()).isZero();
		for (int i = 0; i < 50; i++) {
			ok(run(request("GET", "/api/v1/unknown/x", IP)));
		}
	}

	@Test
	void anExemptLookAlikeCannotHideAProtectedPath() throws Exception {
		for (int i = 0; i < 4; i++) {
			ok(run(merchantAt("/actuator/../api/v1/merchant/x", "k", IP)));
		}
		limited(run(merchant("k", IP)));
	}

	private MockHttpServletRequest merchantAt(String uri, String key, String ip) {
		MockHttpServletRequest request = request("GET", uri, ip);
		request.addHeader("X-API-Key", key);
		return request;
	}

	@Test
	void aZeroPerMinuteLimitDisablesThatBucketOnly() throws Exception {
		Map<String, String> values = tiny();
		values.put("kodicia.ratelimit.ip.per-minute", "0");
		values.put("kodicia.ratelimit.login-ip.per-minute", "0");
		RateLimitFilter noIpLimits = newFilter(registry, values);

		for (int i = 0; i < 300; i++) {
			assertThat(run(noIpLimits, request("POST", "/api/v1/auth/platform/login", IP), r -> {
			}).limited()).isFalse();
		}
		for (int i = 0; i < 4; i++) {
			assertThat(run(noIpLimits, merchant("k", IP), r -> {
			}).limited()).isFalse();
		}
		assertThat(run(noIpLimits, merchant("k", IP), r -> {
		}).limited()).isTrue();
	}

	// ----------------------------------------------------------------------------------------------------- login

	@Test
	void loginEndpointsShareOnePerIpBucketAndEveryPathVariantCountsInIt() throws Exception {
		ok(run(request("POST", "/api/v1/auth/platform/login", IP)));
		ok(run(request("POST", "/api/v1/auth/tenant/login", IP)));
		ok(run(request("POST", "/API/V1/AUTH/platform/login/", IP)));

		limited(run(request("POST", "/api/v1/auth/platform/login", IP)));
		limited(run(request("POST", "/api/v1//auth/./tenant/login;x=1", IP)));
		ok(run(request("POST", "/api/v1/auth/platform/login", "198.51.100.99"))); // another address is unaffected
	}

	// -------------------------------------------------------------------------------------------------- merchant

	@Test
	void aMerchantKeyIsLimitedBeforeTheChainAndOnlyItsOwnBucket() throws Exception {
		for (int i = 0; i < 4; i++) {
			ok(run(merchant("kod_key-a", IP)));
		}
		limited(run(merchant("kod_key-a", IP)));
		ok(run(merchant("kod_key-b", IP))); // another key from the same address
		// the same key from another address is the same bucket: the key is the subject
		limited(run(merchant("kod_key-a", "198.51.100.77")));
	}

	@Test
	void theKeyIsStrippedLikeTheAuthFilterDoesSoPaddingCannotDodgeTheBucket() throws Exception {
		for (int i = 0; i < 4; i++) {
			ok(run(merchant(i % 2 == 0 ? "kod_key-a" : "  kod_key-a  ", IP)));
		}
		limited(run(merchant("\tkod_key-a", IP)));
	}

	@Test
	void everyMerchantPathVariantChargesTheSameKeyBucket() throws Exception {
		List<String> variants = List.of("/api/v1/merchant/transactions", "/api/v1/merchant/transactions/",
				"/api/v1/merchant//transactions", "/api/v1/./merchant/transactions", "/API/V1/MERCHANT/transactions",
				"/api/v1/merchant/transactions;a=b", "/api/v1/%6Derchant/transactions", "/x/../api/v1/merchant/t");
		int limited = 0;
		for (String variant : variants) {
			if (run(merchantAt(variant, "kod_variants", IP)).limited()) {
				limited++;
			}
		}
		assertThat(limited).isEqualTo(variants.size() - 4);
	}

	@Test
	void postingACheckoutSessionHasItsOwnPerKeyBucketAndARejectionDrainsNothingElse() throws Exception {
		MockHttpServletRequest first = merchantAt("/api/v1/merchant/checkout-sessions", "kod_k", IP);
		first.setMethod("POST");
		ok(run(first));
		ok(run(post("/api/v1/merchant/checkout-sessions", "kod_k")));
		limited(run(post("/api/v1/merchant/checkout-sessions", "kod_k")));
		limited(run(post("/api/v1/merchant//Checkout-Sessions/", "kod_k"))); // variants count in the same bucket

		// the two rejected posts consumed nothing: the generic key bucket (4) still has its remaining 2 tokens
		ok(run(merchant("kod_k", IP)));
		ok(run(merchant("kod_k", IP)));
		limited(run(merchant("kod_k", IP)));
		// a GET of the same path is not a creation
		ok(run(merchant("kod_other", IP)));
		MockHttpServletRequest get = merchantAt("/api/v1/merchant/checkout-sessions", "kod_other", IP);
		ok(run(get));
		ok(run(merchantAt("/api/v1/merchant/checkout-sessions", "kod_other", IP)));
	}

	private MockHttpServletRequest post(String uri, String key) {
		MockHttpServletRequest request = merchantAt(uri, key, IP);
		request.setMethod("POST");
		return request;
	}

	@Test
	void anInvalidKeyIsChargedToThePerIpBucketAfterTheChainAnswered401AndCheckedBeforeTheNextLookup() throws Exception {
		AtomicInteger lookups = new AtomicInteger();
		java.util.function.Consumer<HttpServletResponse> unauthorized = response -> {
			lookups.incrementAndGet();
			response.setStatus(401);
		};
		for (int i = 0; i < 3; i++) {
			Outcome outcome = run(filter, merchant("kod_unknown-" + i, IP), unauthorized);
			assertThat(outcome.response().getStatus()).isEqualTo(401);
		}
		Outcome blocked = run(filter, merchant("kod_unknown-3", IP), unauthorized);

		limited(blocked);
		assertThat(lookups.get()).as("no lookup for the blocked request").isEqualTo(3);
		// a different address is not blocked, and a valid key (no 401) from it charges nothing
		for (int i = 0; i < 4; i++) {
			assertThat(run(merchant("kod_valid", "198.51.100.50")).limited()).isFalse();
		}
		assertThat(run(filter, merchant("kod_unknown-x", "198.51.100.50"), unauthorized).response().getStatus())
				.isEqualTo(401);
	}

	@Test
	void aMissingBlankOrOversizedKeyIsAnInvalidKeyRightAway() throws Exception {
		List<String> keys = new ArrayList<>();
		keys.add(null);
		keys.add("");
		keys.add("   ");
		for (String key : keys) {
			registry.clear();
			for (int i = 0; i < 3; i++) {
				ok(run(merchant(key, IP)));
			}
			limited(run(merchant(key, IP)));
		}
		registry.clear();
		String oversized = "k".repeat(300);
		for (int i = 0; i < 3; i++) {
			ok(run(merchant(oversized, IP)));
		}
		limited(run(merchant(oversized, IP)));
		// none of them created a per-key bucket (no key to hash)
		assertThat(registry.keys()).allSatisfy(key -> assertThat(key).doesNotStartWith("merchant-key:"));
	}

	@Test
	void aMalformedEscapeIsLimitedLikeEveryAuthFilterSurfaceSoItCannotDodgeTheBuckets() throws Exception {
		for (int i = 0; i < 4; i++) {
			ok(run(merchantAt("/api/v1/merchant/%zz", "kod_m", IP)));
		}
		limited(run(merchant("kod_m", IP)));
		String other = "198.51.100.70";
		for (int i = 0; i < 3; i++) {
			MockHttpServletRequest request = request("GET", "/api/v1/checkout/%", other);
			request.addHeader("X-Checkout-Token", "tok_m");
			ok(run(request));
		}
		limited(run(widget("tok_m", other)));
	}

	// ----------------------------------------------------------------------------------------------------- widget

	@Test
	void aSessionTokenIsLimitedPerTokenAndPerAddress() throws Exception {
		for (int i = 0; i < 3; i++) {
			ok(run(widget("tok_a", IP)));
		}
		limited(run(widget("tok_a", IP)));
		ok(run(widget("tok_b", IP)));
		// tok_a, tok_b: 4 of the 5 address tokens used... the rejected tok_a request consumed none of them
		ok(run(widget("tok_c", IP)));
		limited(run(widget("tok_d", IP)));
		ok(run(widget("tok_d", "198.51.100.51")));
	}

	@Test
	void aPreflightCountsOnlyInThePerIpBucketNeverInThePerTokenOne() throws Exception {
		for (int i = 0; i < 5; i++) {
			MockHttpServletRequest preflight = preflight(IP, "https://shop.example.com");
			preflight.addHeader("X-Checkout-Token", "tok_pf"); // even if a client sent it, a preflight has no token
			ok(run(preflight));
		}
		limited(run(preflight(IP, "https://shop.example.com")));
		// the token bucket of tok_pf is untouched: from another address it still grants its whole burst
		for (int i = 0; i < 3; i++) {
			ok(run(widget("tok_pf", "198.51.100.52")));
		}
		limited(run(widget("tok_pf", "198.51.100.52")));
	}

	private static MockHttpServletRequest preflight(String ip, String origin) {
		MockHttpServletRequest request = request("OPTIONS", "/api/v1/checkout/session/pay", ip);
		request.addHeader("Origin", origin);
		request.addHeader("Access-Control-Request-Method", "POST");
		return request;
	}

	@Test
	void aRequestWithoutATokenCountsOnlyInThePerIpBucket() throws Exception {
		for (int i = 0; i < 5; i++) {
			ok(run(widget(null, IP)));
		}
		limited(run(widget(null, IP)));
		assertThat(registry.keys()).allSatisfy(key -> assertThat(key).doesNotStartWith("widget-token:"));
	}

	@Test
	void aLimitedWidgetRequestEchoesAWellFormedOriginSoTheBrowserCanReadTheStatus() throws Exception {
		for (int i = 0; i < 3; i++) {
			run(widget("tok_cors", IP));
		}
		MockHttpServletRequest request = widget("tok_cors", IP);
		request.addHeader("Origin", "https://shop.example.com");

		Outcome outcome = run(request);

		limited(outcome);
		MockHttpServletResponse response = outcome.response();
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://shop.example.com");
		assertThat(response.getHeaders("Vary")).contains("Origin");
		assertThat(response.getHeader("Access-Control-Expose-Headers")).isEqualTo("Retry-After");
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	@Test
	void aLimitedWidgetRequestNeverEchoesAnOriginThatIsNotWellFormedOrNotUnique() throws Exception {
		for (String origin : List.of("https://shop.example.com/<script>", "null", "javascript:alert(1)",
				"https://a.com, https://b.com", "https://shop.example.com\r\nX-Evil: 1", "")) {
			registry.clear();
			for (int i = 0; i < 3; i++) {
				run(widget("tok_cors", IP));
			}
			MockHttpServletRequest request = widget("tok_cors", IP);
			request.addHeader("Origin", origin);
			Outcome outcome = run(request);
			limited(outcome);
			assertThat(outcome.response().getHeader("Access-Control-Allow-Origin")).as(origin).isNull();
		}
		registry.clear();
		for (int i = 0; i < 3; i++) {
			run(widget("tok_cors", IP));
		}
		MockHttpServletRequest twoOrigins = widget("tok_cors", IP);
		twoOrigins.addHeader("Origin", "https://a.example.com");
		twoOrigins.addHeader("Origin", "https://b.example.com");
		assertThat(run(twoOrigins).response().getHeader("Access-Control-Allow-Origin")).isNull();
	}

	@Test
	void theOtherSurfacesNeverGetCorsHeadersOnA429() throws Exception {
		for (MockHttpServletRequest request : List.of(merchant("kod_cors", IP), request("POST", "/api/v1/auth/platform/login", IP),
				request("POST", "/api/v1/webhooks/payphone/KEY/NotificacionPago", IP))) {
			registry.clear();
			Outcome last = null;
			for (int i = 0; i < 60; i++) {
				MockHttpServletRequest copy = request("GET", request.getRequestURI(), IP);
				copy.setMethod(request.getMethod());
				copy.addHeader("Origin", "https://shop.example.com");
				if (request.getHeader("X-API-Key") != null) {
					copy.addHeader("X-API-Key", "kod_cors");
				}
				last = run(copy);
				if (last.limited()) {
					break;
				}
			}
			assertThat(last.limited()).isTrue();
			assertThat(last.response().getHeader("Access-Control-Allow-Origin")).isNull();
		}
	}

	// -------------------------------------------------------------------------------------------------- webhooks

	@Test
	void aNotificationEndpointKeyIsLimitedPerKeyKeepingItsCaseAndPerAddress() throws Exception {
		for (int i = 0; i < 3; i++) {
			ok(run(notification("AbCdEf", IP)));
		}
		limited(run(notification("AbCdEf", IP)));
		ok(run(notification("abcdef", IP))); // a different key: case is part of it
		// variants of the same key share its bucket
		limited(run(request("POST", "//api/v1//webhooks/payphone;x=1/AbCdEf/NotificacionPago", IP)));
		limited(run(request("POST", "/api/v1/webhooks/payphone/%41bCdEf/NotificacionPago", IP)));
		// the per-address bucket: 5 requests that were granted (AbCdEf x3 + abcdef x1 + one more)
		ok(run(notification("third", IP)));
		limited(run(notification("fourth", IP)));
		ok(run(notification("fourth", "198.51.100.60")));
	}

	private static MockHttpServletRequest notification(String key, String ip) {
		return request("POST", "/api/v1/webhooks/payphone/" + key + "/NotificacionPago", ip);
	}

	@Test
	void theWebhookKeyNeverAppearsInTheKeysOrTheBody() throws Exception {
		String key = "TOPSECRETENDPOINTKEY";
		for (int i = 0; i < 3; i++) {
			run(notification(key, IP));
		}
		Outcome outcome = run(notification(key, IP));

		limited(outcome);
		assertThat(registry.keys()).noneMatch(k -> k.contains(key) || k.contains(key.toLowerCase()));
		assertThat(outcome.response().getContentAsString()).doesNotContain(key);
		assertThat(outcome.response().getHeaderNames().stream().map(outcome.response()::getHeaders).toList().toString())
				.doesNotContain(key);
	}

	// ---------------------------------------------------------------------------------------------------- admin

	@Test
	void anAdminRequestThatNoFilterAuthenticatedCountsOnlyInThePerIpBucket() throws Exception {
		for (int i = 0; i < 50; i++) {
			ok(run(request("GET", "/api/v1/tenants", IP)));
		}
		limited(run(request("GET", "/api/v1/admin/reports", IP)));
	}

	// --------------------------------------------------------------------------------------------------- 429 shape

	private List<Outcome> limitedOutcomes() throws Exception {
		List<Outcome> outcomes = new ArrayList<>();
		for (int s = 0; s < 6; s++) {
			registry.clear();
			Outcome last = null;
			for (int i = 0; i < 60; i++) {
				MockHttpServletRequest request = switch (s) {
					case 0 -> request("GET", "/api/v1/unknown/x", IP);
					case 1 -> request("POST", "/api/v1/auth/platform/login", IP);
					case 2 -> merchant("kod_shape", IP);
					case 3 -> widget("tok_shape", IP);
					case 4 -> notification("ShapeKey", IP);
					default -> request("GET", "/api/v1/tenants", IP);
				};
				last = run(request);
				if (last.limited()) {
					break;
				}
			}
			assertThat(last.limited()).as("surface %d", s).isTrue();
			outcomes.add(last);
		}
		return outcomes;
	}

	@Test
	void the429IsAProblemJsonWithTheFixedDetailAndARetryAfter() throws Exception {
		Outcome outcome = limitedOutcomes().get(1); // login: 60/min -> one token per second
		MockHttpServletResponse response = outcome.response();

		assertThat(response.getStatus()).isEqualTo(429);
		assertThat(response.getContentType()).startsWith("application/problem+json");
		assertThat(response.getHeader("Retry-After")).isEqualTo("1");
		JsonNode body = json.readTree(response.getContentAsString());
		assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
		assertThat(body.get("type").asString()).isEqualTo("about:blank");
		assertThat(body.get("title").asString()).isEqualTo("Too Many Requests");
		assertThat(body.get("status").asInt()).isEqualTo(429);
		assertThat(body.get("detail").asString()).isEqualTo(DETAIL);
		assertThat(body.get("instance").asString()).isEqualTo("/api/v1/auth/platform/login");
	}

	@Test
	void every429HasTheSameBodyAndTheSameHeadersWhateverTheSurface() throws Exception {
		List<Outcome> outcomes = limitedOutcomes();
		Set<String> headerNames = null;
		for (Outcome outcome : outcomes) {
			MockHttpServletResponse response = outcome.response();
			JsonNode body = json.readTree(response.getContentAsString());
			assertThat(body.get("detail").asString()).isEqualTo(DETAIL);
			assertThat(body.get("status").asInt()).isEqualTo(429);
			assertThat(body.get("title").asString()).isEqualTo("Too Many Requests");
			assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
			assertThat(response.getContentType()).startsWith("application/problem+json");
			assertThat(response.getHeader("Retry-After")).matches("[1-9][0-9]{0,3}");
			assertThat(Integer.parseInt(response.getHeader("Retry-After"))).isBetween(1, 3600);
			assertThat(response.getHeader("WWW-Authenticate")).isNull();
			assertThat(response.getStatus()).isNotEqualTo(401);
			Set<String> names = new TreeSet<>(response.getHeaderNames());
			if (headerNames == null) {
				headerNames = names;
			}
			assertThat(names).isEqualTo(headerNames);
		}
		assertThat(headerNames).containsExactlyInAnyOrder("Content-Type", "Retry-After");
	}

	@Test
	void theRetryAfterTracksTheRefillOfTheBucketThatLimited() throws Exception {
		Map<String, String> values = tiny();
		limit(values, "login-ip", 6, 1); // one token every 10 s
		RateLimitFilter slow = newFilter(registry, values);
		MockHttpServletRequest login = request("POST", "/api/v1/auth/platform/login", IP);
		assertThat(run(slow, login, r -> {
		}).limited()).isFalse();

		Outcome first = run(slow, request("POST", "/api/v1/auth/platform/login", IP), r -> {
		});
		assertThat(first.response().getHeader("Retry-After")).isEqualTo("10");

		clock.advance(Duration.ofMillis(9_500));
		assertThat(run(slow, request("POST", "/api/v1/auth/platform/login", IP), r -> {
		}).response().getHeader("Retry-After")).isEqualTo("1"); // 0.5 s left, rounded up to a whole second

		clock.advance(Duration.ofMillis(500));
		assertThat(run(slow, request("POST", "/api/v1/auth/platform/login", IP), r -> {
		}).limited()).isFalse();
	}

	@Test
	void the429DoesNotEchoTheWebhookEndpointKeyInTheInstance() throws Exception {
		Outcome outcome = limitedOutcomes().get(4);
		JsonNode body = json.readTree(outcome.response().getContentAsString());

		assertThat(body.get("instance").asString()).doesNotContain("ShapeKey").isEqualTo("/api/v1/webhooks");
	}

	// ----------------------------------------------------------------------------------------------- client address

	@Test
	void onlyTheRemoteAddressIdentifiesTheClientForwardedHeadersAreIgnored() throws Exception {
		for (int i = 0; i < 50; i++) {
			MockHttpServletRequest request = request("GET", "/api/v1/unknown/x", IP);
			request.addHeader("X-Forwarded-For", "203.0.113." + i); // a fresh spoofed address every time
			request.addHeader("Forwarded", "for=192.0.2." + i);
			request.addHeader("X-Real-IP", "10.0.0." + i);
			request.addHeader("X-Client-IP", "10.1.0." + i);
			request.addHeader("True-Client-IP", "10.2.0." + i);
			ok(run(request));
		}
		MockHttpServletRequest spoofed = request("GET", "/api/v1/unknown/x", IP);
		spoofed.addHeader("X-Forwarded-For", "203.0.113.200");
		limited(run(spoofed));

		// pretending to be someone else does not spend that someone's bucket either
		MockHttpServletRequest victim = request("GET", "/api/v1/unknown/x", "203.0.113.200");
		ok(run(victim));
		assertThat(registry.keys()).hasSize(2);
	}

	// ------------------------------------------------------------------------------------------------- subjects

	@Test
	void noClearSubjectIsEverStoredAsAKey() throws Exception {
		MockHttpServletRequest merchant = merchant("kod_CLEARAPIKEY", "203.0.113.5");
		run(merchant);
		MockHttpServletRequest widget = widget("tok_CLEARTOKEN", "203.0.113.5");
		run(widget);
		run(notification("CLEARNOTIFYKEY", "203.0.113.5"));

		assertThat(registry.keys()).isNotEmpty().allSatisfy(key -> assertThat(key).doesNotContain("CLEAR")
				.doesNotContain("203.0.113.5").matches("[a-z-]+:[A-Za-z0-9_-]{22}"));
	}

	@Test
	void aMissingRemoteAddressStillGetsABucketInsteadOfFailing() throws Exception {
		MockHttpServletRequest request = request("GET", "/api/v1/unknown/x", null);
		request.setRemoteAddr(null);
		ok(run(request));
	}

	// --------------------------------------------------------------------------------------------------- stats

	@Test
	void theStatsCountEveryAllowedAndEveryLimitedBucket() throws Exception {
		for (int i = 0; i < 4; i++) {
			run(merchant("kod_stats", IP)); // 4 allowed
		}
		run(merchant("kod_stats", IP)); // limited by merchant-key

		assertThat(stats.allowed("merchant-key")).isEqualTo(4);
		assertThat(stats.limited("merchant-key")).isEqualTo(1);
		assertThat(stats.allowed("ip")).isEqualTo(4);
		assertThat(stats.limited("ip")).isZero();
	}

	// ------------------------------------------------------------------------------------------------ fail open

	@Test
	void ifTheLimiterFailsTheRequestGoesThroughAndTheFailureIsLoggedOncePerMinuteWithoutSubjects() throws Exception {
		RateLimiterRegistry broken = new RateLimiterRegistry(clock, 1_000, stats) {
			@Override
			public Decision acquire(List<Probe> charge, List<Probe> check) {
				throw new IllegalStateException("boom for alice@example.com kod_SECRETKEY 198.51.100.10");
			}
		};
		RateLimitFilter failing = newFilter(broken, tiny());

		for (int i = 0; i < 20; i++) {
			Outcome outcome = run(failing, merchant("kod_SECRETKEY", IP), r -> {
			});
			assertThat(outcome.chainCalls()).isEqualTo(1);
			assertThat(outcome.response().getStatus()).isEqualTo(200);
			clock.advance(Duration.ofSeconds(1));
		}

		assertThat(failOpenLines).hasSize(1);
		assertThat(failOpenLines.get(0)).contains("IllegalStateException").doesNotContain("alice").doesNotContain("SECRET")
				.doesNotContain("198.51.100.10");

		clock.advance(Duration.ofMinutes(2));
		run(failing, merchant("kod_SECRETKEY", IP), r -> {
		});
		assertThat(failOpenLines).hasSize(2);
	}

	@Test
	void ifTheHasherFailsTheRequestAlsoGoesThrough() throws Exception {
		SubjectHasher broken = new SubjectHasher(null) {
			@Override
			public String hash(String subject) {
				throw new IllegalStateException("no digest");
			}
		};
		RateLimitFilter failing = new RateLimitFilter(registry, props(tiny()), broken,
				new FailOpenReporter(failOpenLines::add, clock, Duration.ofMinutes(1)));

		Outcome outcome = run(failing, merchant("kod_k", IP), r -> {
		});

		assertThat(outcome.chainCalls()).isEqualTo(1);
		assertThat(failOpenLines).hasSize(1);
	}

	@Test
	void aFailureInTheChainIsNotSwallowedAndTheChainRunsExactlyOnce() {
		AtomicInteger calls = new AtomicInteger();
		FilterChain exploding = (req, res) -> {
			calls.incrementAndGet();
			throw new ServletException("downstream failure");
		};

		assertThatThrownBy(() -> filter.doFilter(merchant("kod_k", IP), new MockHttpServletResponse(), exploding))
				.isInstanceOf(ServletException.class).hasMessage("downstream failure");
		assertThat(calls.get()).isEqualTo(1);
		assertThat(failOpenLines).isEmpty();
	}

	@Test
	void aFailureWhileChargingTheInvalidKeyBucketAfterTheChainNeverChangesTheResponse() throws Exception {
		RateLimiterRegistry flaky = new RateLimiterRegistry(clock, 1_000, stats) {
			@Override
			public boolean charge(Probe probe) {
				throw new IllegalStateException("late failure");
			}
		};
		RateLimitFilter failing = newFilter(flaky, tiny());

		Outcome outcome = run(failing, merchant("kod_unknown", IP), response -> response.setStatus(401));

		assertThat(outcome.response().getStatus()).isEqualTo(401);
		assertThat(failOpenLines).hasSize(1);
	}
}
