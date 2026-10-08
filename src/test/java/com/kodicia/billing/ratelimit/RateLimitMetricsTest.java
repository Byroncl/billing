package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * T39d: the rate limiter and lockout stats are exported as metrics through a MeterBinder. Reuses the shared limiter
 * context (no extra Spring context): the counters read the live {@link RateLimitStats} bean, so a real limited request
 * shows up as {@code result="limited"} and the bucket label is always one of the fixed bucket names.
 */
class RateLimitMetricsTest extends RateLimitIntegrationTestBase {

	@Autowired
	MeterRegistry meters;

	private double requests(String bucket, String result) {
		FunctionCounter counter = meters.find("kodicia.ratelimit.requests").tags("bucket", bucket, "result", result)
				.functionCounter();
		assertThat(counter).as("series bucket=%s result=%s", bucket, result).isNotNull();
		return counter.count();
	}

	@Test
	void everyBucketHasAnAllowedAndALimitedSeriesFromTheStart() {
		for (String bucket : RateLimitBuckets.ALL) {
			assertThat(requests(bucket, "allowed")).as(bucket).isZero();
			assertThat(requests(bucket, "limited")).as(bucket).isZero();
		}
		assertThat(requests(RateLimitBuckets.LOGIN_LOCKOUT, "allowed")).isZero();
		assertThat(requests(RateLimitBuckets.LOGIN_LOCKOUT, "limited")).isZero();
		assertThat(meters.find("kodicia.login.lockouts.started").functionCounter()).isNotNull();
	}

	@Test
	void aLimitedRequestIsCountedPerBucketAndResult() throws Exception {
		for (int i = 0; i < 51; i++) {
			mvc.perform(from(get("/api/v1/rl-other"), ADDRESS));
		}
		assertThat(requests(RateLimitBuckets.IP, "allowed")).isEqualTo(50);
		assertThat(requests(RateLimitBuckets.IP, "limited")).isEqualTo(1);
		assertThat(requests(RateLimitBuckets.LOGIN_IP, "limited")).isZero();
	}

	@Test
	void lockoutsStartedAreCountedWithoutLabels() {
		stats.recordAllowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED);
		stats.recordAllowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED);
		FunctionCounter started = meters.find("kodicia.login.lockouts.started").functionCounter();
		assertThat(started).isNotNull();
		assertThat(started.count()).isEqualTo(2);
		assertThat(started.getId().getTags()).isEmpty();
		// the started event is not a request bucket
		assertThat(meters.find("kodicia.ratelimit.requests").tag("bucket", RateLimitBuckets.LOGIN_LOCKOUT_STARTED)
				.functionCounter()).isNull();
	}

	@Test
	void labelValuesStayInsideTheClosedBucketSet() {
		Set<String> allowed = new java.util.HashSet<>(RateLimitBuckets.ALL);
		allowed.add(RateLimitBuckets.LOGIN_LOCKOUT);
		List<Meter> series = new java.util.ArrayList<>(meters.find("kodicia.ratelimit.requests").meters());
		assertThat(series).hasSize(allowed.size() * 2);
		Set<String> buckets = series.stream().map(m -> m.getId().getTag("bucket")).collect(Collectors.toSet());
		assertThat(buckets).isEqualTo(allowed);
		assertThat(series).allSatisfy(m -> {
			assertThat(m.getId().getTags()).hasSize(2);
			assertThat(m.getId().getTag("result")).isIn("allowed", "limited");
		});
	}
}
