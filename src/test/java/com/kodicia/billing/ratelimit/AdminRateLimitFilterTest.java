package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The post-authentication admin limiter: per platform user, charged only once a user is authenticated. */
class AdminRateLimitFilterTest {

	MutableClock clock;
	InMemoryRateLimitStats stats;
	RateLimiterRegistry registry;
	List<String> failOpenLines;
	AdminRateLimitFilter filter;
	final SubjectHasher hasher = new SubjectHasher(null);

	@BeforeEach
	void setUp() {
		clock = new MutableClock(Instant.parse("2026-05-01T12:00:00Z"));
		stats = new InMemoryRateLimitStats();
		registry = new RateLimiterRegistry(clock, 1_000, stats);
		failOpenLines = new ArrayList<>();
		filter = newFilter(registry);
	}

	AdminRateLimitFilter newFilter(RateLimiterRegistry registry) {
		return new AdminRateLimitFilter(registry, RateLimitFilterTest.props(RateLimitFilterTest.tiny()), hasher,
				new FailOpenReporter(failOpenLines::add, clock, Duration.ofMinutes(1)));
	}

	private static MockHttpServletRequest admin(UUID user, String ip) {
		MockHttpServletRequest request = RateLimitFilterTest.request("GET", "/api/v1/admin/reports", ip);
		if (user != null) {
			request.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(user));
		}
		return request;
	}

	private int run(AdminRateLimitFilter target, MockHttpServletRequest request, MockHttpServletResponse response)
			throws Exception {
		AtomicInteger calls = new AtomicInteger();
		target.doFilter(request, response, (req, res) -> calls.incrementAndGet());
		return calls.get();
	}

	private boolean allowed(UUID user, String ip) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		return run(filter, admin(user, ip), response) == 1 && response.getStatus() == 200;
	}

	@Test
	void anAuthenticatedUserIsLimitedPerUserWhateverTheAddress() throws Exception {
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
		assertThat(run(filter, admin(user, "198.51.100.1"), limited)).isZero();
		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Retry-After")).isEqualTo("10"); // 6 per minute

		clock.advance(Duration.ofSeconds(9));
		MockHttpServletResponse almost = new MockHttpServletResponse();
		run(filter, admin(user, "198.51.100.1"), almost);
		assertThat(almost.getStatus()).isEqualTo(429);
		assertThat(almost.getHeader("Retry-After")).isEqualTo("1");

		clock.advance(Duration.ofSeconds(1));
		assertThat(allowed(user, "198.51.100.1")).isTrue();
	}

	@Test
	void theBodyIsTheSameProblemAsEverySurfaceAndNeverNamesTheUser() throws Exception {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 3; i++) {
			allowed(user, "198.51.100.1");
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		run(filter, admin(user, "198.51.100.1"), response);

		JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
		assertThat(response.getContentType()).startsWith("application/problem+json");
		assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
		assertThat(body.get("detail").asString()).isEqualTo("Too many requests. Please retry later.");
		assertThat(response.getContentAsString()).doesNotContain(user.toString());
		assertThat(registry.keys()).hasSize(1).allSatisfy(key -> assertThat(key).doesNotContain(user.toString())
				.startsWith("admin-user:"));
		assertThat(new java.util.TreeSet<>(response.getHeaderNames())).containsExactly("Content-Type", "Retry-After");
	}

	@Test
	void aRequestWithNoAuthenticatedUserPassesUntouched() throws Exception {
		for (int i = 0; i < 100; i++) {
			assertThat(allowed(null, "198.51.100.1")).isTrue();
		}
		assertThat(registry.size()).isZero();
	}

	@Test
	void aRequestThatIsNotUnderAnAdminPrefixIsNeverCharged() throws Exception {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 10; i++) {
			MockHttpServletRequest request = RateLimitFilterTest.request("GET", "/api/v1/merchant/x", "198.51.100.1");
			request.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(user));
			MockHttpServletResponse response = new MockHttpServletResponse();
			assertThat(run(filter, request, response)).isEqualTo(1);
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
		AdminRateLimitFilter failing = newFilter(broken);
		MockHttpServletResponse response = new MockHttpServletResponse();

		assertThat(run(failing, admin(UUID.randomUUID(), "198.51.100.1"), response)).isEqualTo(1);
		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(failOpenLines).hasSize(1);
	}

	@Test
	void theStatsCountTheUserBucket() throws Exception {
		UUID user = UUID.randomUUID();
		for (int i = 0; i < 4; i++) {
			allowed(user, "198.51.100.1");
		}

		assertThat(stats.allowed("admin-user")).isEqualTo(3);
		assertThat(stats.limited("admin-user")).isEqualTo(1);
	}

	@Test
	void aZeroPerMinuteLimitDisablesIt() throws Exception {
		java.util.Map<String, String> values = RateLimitFilterTest.tiny();
		values.put("kodicia.ratelimit.admin-user.per-minute", "0");
		AdminRateLimitFilter unlimited = new AdminRateLimitFilter(registry, RateLimitFilterTest.props(values), hasher,
				new FailOpenReporter(failOpenLines::add, clock, Duration.ofMinutes(1)));
		UUID user = UUID.randomUUID();

		for (int i = 0; i < 50; i++) {
			assertThat(run(unlimited, admin(user, "198.51.100.1"), new MockHttpServletResponse())).isEqualTo(1);
		}
	}
}
