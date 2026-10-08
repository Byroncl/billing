package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

/** What the configuration creates, and when. No web server, no database: just the wiring. */
class RateLimitConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(RateLimitConfig.class).withPropertyValues("kodicia.ratelimit.sweep-interval-ms=600000");

	@Test
	void enabledByDefaultItCreatesTheRegistryBothFiltersAndTheSweeper() {
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(RateLimiterRegistry.class).hasSingleBean(RateLimitSweeper.class)
					.hasSingleBean(RateLimitStats.class).hasSingleBean(SubjectHasher.class)
					.hasSingleBean(FailOpenReporter.class);
			Map<String, FilterRegistrationBean> registrations = context.getBeansOfType(FilterRegistrationBean.class);
			assertThat(registrations.values()).extracting(FilterRegistrationBean::getFilter)
					.hasAtLeastOneElementOfType(RateLimitFilter.class)
					.hasAtLeastOneElementOfType(AdminRateLimitFilter.class)
						.hasAtLeastOneElementOfType(TenantRateLimitFilter.class);
			assertThat(registrations).hasSize(3);
		});
	}

	@Test
	void theFiltersAreRegistrationsNotScannedComponentsSoSliceTestsAreUnaffected() {
		runner.run(context -> {
			assertThat(context.getBeanNamesForType(RateLimitFilter.class)).isEmpty();
			assertThat(context.getBeanNamesForType(AdminRateLimitFilter.class)).isEmpty();
		});
	}

	@Test
	void disabledItCreatesNoFilterNoRegistryAndNoSweeperButTheStatsStayWireable() {
		runner.withPropertyValues("kodicia.ratelimit.enabled=false").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(RateLimiterRegistry.class).doesNotHaveBean(RateLimitSweeper.class)
					.doesNotHaveBean(FilterRegistrationBean.class);
			assertThat(context).hasSingleBean(RateLimitStats.class);
		});
	}

	@Test
	void theSweeperHasItsOwnSwitchLikeTheOutboxSchedulers() {
		runner.withPropertyValues("kodicia.ratelimit.sweep-enabled=false").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(RateLimitSweeper.class).hasSingleBean(RateLimiterRegistry.class);
			assertThat(context.getBeansOfType(FilterRegistrationBean.class)).hasSize(3);
		});
	}

	@Test
	void anInvalidPepperStopsTheStartupWithoutPrintingIt() {
		String bad = "not-base64-pepper-VALUE!!";
		runner.withPropertyValues("kodicia.ratelimit.pepper=" + bad).run(context -> {
			assertThat(context).hasFailed();
			StringBuilder messages = new StringBuilder();
			for (Throwable t = context.getStartupFailure(); t != null; t = t.getCause()) {
				messages.append(t.getMessage()).append('|');
			}
			assertThat(messages.toString()).contains("kodicia.ratelimit.pepper").doesNotContain(bad);
		});
	}

	@Test
	void aValidPepperTurnsTheHasherIntoAKeyedOne() {
		runner.withPropertyValues("kodicia.ratelimit.pepper=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")
				.run(context -> assertThat(context.getBean(SubjectHasher.class).peppered()).isTrue());
	}

	@Test
	void withoutAPepperTheHasherIsThePlainOne() {
		runner.run(context -> assertThat(context.getBean(SubjectHasher.class).peppered()).isFalse());
	}

	@Test
	void theLimiterRunsBeforeEveryAuthFilterAndTheAdminLimiterAfterThePlatformFilter() {
		// auth orders (AuthFilterConfig): platform 8, preflight 9, api key 10, checkout token 11
		assertThat(RateLimitConfig.ORDER).isLessThan(8);
		assertThat(RateLimitConfig.ADMIN_USER_ORDER).isGreaterThan(8).isNotIn(9, 10, 11);
	}

	@Test
	void theTenantLimiterRunsAfterTheTenantAuthenticationFilterOnItsOwnNumber() {
		// tenant orders: authentication 14, per user limiter 15, permission check 16 (see AuthFilterConfig)
		assertThat(RateLimitConfig.TENANT_USER_ORDER).isEqualTo(15).isGreaterThan(14).isNotEqualTo(RateLimitConfig.ADMIN_USER_ORDER)
				.isGreaterThan(RateLimitConfig.ORDER);
	}
}
