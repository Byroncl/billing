package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class RateLimitPropertiesTest {

	private static RateLimitProperties bind(Map<String, String> values) {
		Map<String, Object> source = new LinkedHashMap<>(values);
		return new Binder(new MapConfigurationPropertySource(source)).bindOrCreate("kodicia.ratelimit",
				RateLimitProperties.class);
	}

	@Test
	void theDefaultsAreTheDocumentedGenerousLimits() {
		RateLimitProperties p = bind(Map.of());

		assertThat(p.enabled()).isTrue();
		assertThat(p.pepper()).isEmpty();
		assertThat(p.pepperBytes()).isEmpty();
		assertThat(p.maxBuckets()).isEqualTo(50_000);
		assertThat(p.sweepEnabled()).isTrue();
		assertThat(p.sweepIntervalMs()).isEqualTo(30_000);
		assertLimit(p.ip(), 600, 600);
		assertLimit(p.loginIp(), 20, 20);
		assertLimit(p.merchantKey(), 600, 100);
		assertLimit(p.merchantCreateSession(), 120, 120);
		assertLimit(p.merchantInvalidIp(), 60, 60);
		assertLimit(p.widgetToken(), 120, 120);
		assertLimit(p.widgetIp(), 300, 300);
		assertLimit(p.webhookKey(), 120, 120);
		assertLimit(p.webhookIp(), 300, 300);
		assertLimit(p.adminUser(), 600, 600);
		assertLimit(p.tenantUser(), 600, 600);
	}

	@Test
	void theTenantUserLimitIsConfigurableLikeTheOthers() {
		RateLimitProperties p = bind(Map.of("kodicia.ratelimit.tenant-user.per-minute", "30", "kodicia.ratelimit.tenant-user.burst", "7"));
		assertLimit(p.tenantUser(), 30, 7);
		assertThat(bind(Map.of("kodicia.ratelimit.tenant-user.per-minute", "0")).tenantUser().active()).isFalse();
		assertThatThrownBy(() -> bind(Map.of("kodicia.ratelimit.tenant-user.burst", "1000001"))).isInstanceOf(BindException.class);
		assertThatThrownBy(() -> bind(Map.of("kodicia.ratelimit.tenant-user.per-minute", "-1"))).isInstanceOf(BindException.class);
		assertThat(bind(Map.of()).toString()).contains("tenantUser=");
	}

	private static void assertLimit(RateLimitProperties.Limit limit, int perMinute, int burst) {
		assertThat(limit.perMinute()).as("perMinute").isEqualTo(perMinute);
		assertThat(limit.burst()).as("burst").isEqualTo(burst);
		assertThat(limit.active()).isTrue();
	}

	@Test
	void overridesAreBoundAndTheBurstDefaultsToThePerMinuteRate() {
		RateLimitProperties p = bind(Map.of("kodicia.ratelimit.enabled", "false", "kodicia.ratelimit.login-ip.per-minute",
				"7", "kodicia.ratelimit.merchant-key.burst", "5", "kodicia.ratelimit.max-buckets", "1000",
				"kodicia.ratelimit.sweep-interval-ms", "50"));

		assertThat(p.enabled()).isFalse();
		assertLimit(p.loginIp(), 7, 7);
		assertLimit(p.merchantKey(), 600, 5);
		assertThat(p.maxBuckets()).isEqualTo(1000);
		assertThat(p.sweepIntervalMs()).isEqualTo(50);
	}

	@Test
	void zeroDisablesThatOneLimitOnly() {
		RateLimitProperties p = bind(Map.of("kodicia.ratelimit.widget-ip.per-minute", "0"));

		assertThat(p.widgetIp().active()).isFalse();
		assertThat(p.widgetToken().active()).isTrue();
	}

	@Test
	void negativeOrOutOfRangeValuesAreRejectedAtStartup() {
		for (Map<String, String> bad : new Map[] { Map.of("kodicia.ratelimit.ip.per-minute", "-1"),
				Map.of("kodicia.ratelimit.ip.per-minute", "1000001"), Map.of("kodicia.ratelimit.ip.burst", "0"),
				Map.of("kodicia.ratelimit.ip.burst", "-5"), Map.of("kodicia.ratelimit.admin-user.burst", "1000001"),
				Map.of("kodicia.ratelimit.max-buckets", "5"), Map.of("kodicia.ratelimit.sweep-interval-ms", "0") }) {
			assertThatThrownBy(() -> bind(bad)).as(bad.toString()).isInstanceOf(BindException.class);
		}
	}

	@Test
	void aPepperMustBeBase64OfAtLeast16BytesAndIsNeverEchoedInTheError() {
		String good = Base64.getEncoder().encodeToString("0123456789abcdef0123".getBytes());
		RateLimitProperties p = bind(Map.of("kodicia.ratelimit.pepper", good));
		assertThat(p.pepperBytes()).hasSize(20);

		// The pepper is secret material: it is checked when the hasher is built (still at startup), NOT while binding,
		// because a binding error would print the property value.
		for (String bad : new String[] { "not base64 !!!", Base64.getEncoder().encodeToString("short".getBytes()) }) {
			RateLimitProperties bound = bind(Map.of("kodicia.ratelimit.pepper", bad));
			assertThatThrownBy(bound::pepperBytes).isInstanceOf(IllegalArgumentException.class)
					.satisfies(e -> assertThat(rootMessages(e)).doesNotContain(bad));
		}
	}

	private static String rootMessages(Throwable t) {
		StringBuilder sb = new StringBuilder();
		for (Throwable c = t; c != null; c = c.getCause()) {
			sb.append(c.getMessage()).append('|');
		}
		return sb.toString();
	}

	@Test
	void theClassIsBoundFromTheDocumentedPrefix() {
		assertThat(RateLimitProperties.class.getAnnotation(ConfigurationProperties.class).prefix())
				.isEqualTo("kodicia.ratelimit");
	}
}
