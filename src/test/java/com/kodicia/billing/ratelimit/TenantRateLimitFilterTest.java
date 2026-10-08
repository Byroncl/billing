package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The post-authentication tenant limiter: per tenant user, charged only once a tenant user is authenticated. */
class TenantRateLimitFilterTest {

	MutableClock clock;
	InMemoryRateLimitStats stats;
	RateLimiterRegistry registry;
	List<String> failOpenLines;
	TenantRateLimitFilter filter;
	final SubjectHasher hasher = new SubjectHasher(null);

	private static Map<String, String> tinyTenant() {
		Map<String, String> values = RateLimitFilterTest.tiny();
		RateLimitFilterTest.limit(values, "tenant-user", 6, 3);
		return values;
	}

	@BeforeEach
	void setUp() {
		clock = new MutableClock(Instant.parse("2026-05-01T12:00:00Z"));
		stats = new InMemoryRateLimitStats();
		registry = new RateLimiterRegistry(clock, 1_000, stats);
		failOpenLines = new ArrayList<>();
		filter = newFilter(registry, tinyTenant());
	}

	TenantRateLimitFilter newFilter(RateLimiterRegistry registry, Map<String, String> values) {
		return new TenantRateLimitFilter(registry, RateLimitFilterTest.props(values), hasher,
				new FailOpenReporter(failOpenLines::add, clock, Duration.ofMinutes(1)));
	}

	private static MockHttpServletRequest tenant(UUID user, String ip) {
		MockHttpServletRequest request = RateLimitFilterTest.request("GET", "/api/v1/tenant/transactions", ip);
		if (user != null) {
			request.setAttribute(TenantContext.ATTRIBUTE, new TenantPrincipal(user, UUID.randomUUID(), 1L, 2L));
		}
		return request;
	}

	private int run(TenantRateLimitFilter target, MockHttpServletRequest request, MockHttpServletResponse response)
			throws Exception {
		AtomicInteger calls = new AtomicInteger();
		target.doFilter(request, response, (req, res) -> calls.incrementAndGet());
		return calls.get();
	}

	private boolean allowed(UUID user, String ip) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		return run(filter, tenant(user, ip), response) == 1 && response.getStatus() == 200;
	}

	@Test
	void anAuthenticatedTenantUserIsLimitedPerUserWhateverTheAddress() throws Exception {
		UUID alice = UUID.randomUUID();
		UUID bob = UUID.randomUUID();

		assertThat(allowed(alice, "198.51.100.1")).isTrue();
		assertThat(allowed(alice, "198.51.100.2")).isTrue();
		assertThat(allowed(alice, "198.51.100.3")).isTrue();
		assertThat(allowed(alice, "198.51.100.4")).isFalse(); // burst 3, wherever the request comes from
		assertThat(allowed(bob, "198.51.100.1")).isTrue();
	}

	@Test
	void theBucketRefillsAtTheConfiguredRateAndTheRetryAfterSaysWhen() throws Exception {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 3; i++) {
			assertThat(allowed(user, "198.51.100.1")).isTrue();
		}
		MockHttpServletResponse limited = new MockHttpServletResponse();
		assertThat(run(filter, tenant(user, "198.51.100.1"), limited)).isZero();
		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Retry-After")).isEqualTo("10"); // 6 per minute

		clock.advance(Duration.ofSeconds(10));
		assertThat(allowed(user, "198.51.100.1")).isTrue();
	}

	@Test
	void theBodyIsTheSameProblemAsEverySurfaceAndNeverNamesTheUser() throws Exception {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 3; i++) {
			allowed(user, "198.51.100.1");
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		run(filter, tenant(user, "198.51.100.1"), response);

		JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
		assertThat(response.getContentType()).startsWith("application/problem+json");
		assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
		assertThat(body.get("detail").asString()).isEqualTo("Too many requests. Please retry later.");
		assertThat(response.getContentAsString()).doesNotContain(user.toString());
		assertThat(registry.keys()).hasSize(1)
				.allSatisfy(key -> assertThat(key).doesNotContain(user.toString()).startsWith("tenant-user:"));
		assertThat(new java.util.TreeSet<>(response.getHeaderNames())).containsExactly("Content-Type", "Retry-After");
	}

	@Test
	void aRequestWithNoTenantPrincipalPassesUntouched() throws Exception {
		for (int i = 0; i < 100; i++) {
			assertThat(allowed(null, "198.51.100.1")).isTrue();
		}
		MockHttpServletRequest platform = RateLimitFilterTest.request("GET", "/api/v1/tenant/me", "198.51.100.1");
		platform.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(UUID.randomUUID()));
		assertThat(run(filter, platform, new MockHttpServletResponse())).isEqualTo(1);
		assertThat(registry.size()).isZero();
	}

	@Test
	void aRequestThatIsNotUnderTheTenantPrefixIsNeverCharged() throws Exception {
		UUID user = UUID.randomUUID();
		for (String uri : List.of("/api/v1/merchant/x", "/api/v1/tenants", "/api/v1/admin/x", "/api/v1/tenantx")) {
			for (int i = 0; i < 10; i++) {
				MockHttpServletRequest request = RateLimitFilterTest.request("GET", uri, "198.51.100.1");
				request.setAttribute(TenantContext.ATTRIBUTE, new TenantPrincipal(user, UUID.randomUUID(), 1L, 2L));
				assertThat(run(filter, request, new MockHttpServletResponse())).as(uri).isEqualTo(1);
			}
		}
		assertThat(registry.size()).isZero();
	}

	@Test
	void ifTheLimiterFailsTheAuthenticatedRequestGoesThrough() throws Exception {
		RateLimiterRegistry broken = new RateLimiterRegistry(clock, 1_000, stats) {
			@Override
			public Decision acquire(List<Probe> charge, List<Probe> check) {
				throw new IllegalStateException("boom");
			}
		};
		TenantRateLimitFilter failing = newFilter(broken, tinyTenant());
		MockHttpServletResponse response = new MockHttpServletResponse();

		assertThat(run(failing, tenant(UUID.randomUUID(), "198.51.100.1"), response)).isEqualTo(1);
		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(failOpenLines).hasSize(1);
	}

	@Test
	void theStatsCountTheUserBucketUnderItsOwnName() throws Exception {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 4; i++) {
			allowed(user, "198.51.100.1");
		}

		assertThat(stats.allowed("tenant-user")).isEqualTo(3);
		assertThat(stats.limited("tenant-user")).isEqualTo(1);
		assertThat(stats.allowed("admin-user")).isZero();
		assertThat(RateLimitBuckets.ALL).contains("tenant-user");
	}

	@Test
	void aZeroPerMinuteLimitDisablesIt() throws Exception {
		Map<String, String> values = tinyTenant();
		values.put("kodicia.ratelimit.tenant-user.per-minute", "0");
		TenantRateLimitFilter unlimited = newFilter(registry, values);
		UUID user = UUID.randomUUID();

		for (int i = 0; i < 50; i++) {
			assertThat(run(unlimited, tenant(user, "198.51.100.1"), new MockHttpServletResponse())).isEqualTo(1);
		}
	}

	@Test
	void theDefaultIs600PerMinuteWithABurstOf600AndTheKeysAreDocumented() {
		RateLimitProperties defaults = RateLimitFilterTest.props(Map.of());
		assertThat(defaults.tenantUser().perMinute()).isEqualTo(600);
		assertThat(defaults.tenantUser().burst()).isEqualTo(600);
		RateLimitProperties custom = RateLimitFilterTest.props(
				Map.of("kodicia.ratelimit.tenant-user.per-minute", "30", "kodicia.ratelimit.tenant-user.burst", "7"));
		assertThat(custom.tenantUser().perMinute()).isEqualTo(30);
		assertThat(custom.tenantUser().burst()).isEqualTo(7);
	}
}
