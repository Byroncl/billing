package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.auth.ApiKeyAuthenticationFilter;
import com.kodicia.billing.auth.CheckoutCorsPreflightFilter;
import com.kodicia.billing.auth.CheckoutTokenFilter;
import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;

/** The order that makes the limiter useful: pre-auth limiter first (no lookup for a limited request), admin after auth. */
class RateLimitFilterOrderTest extends RateLimitIntegrationTestBase {

	@Autowired
	ApplicationContext context;

	private Map<Class<?>, Integer> orders() {
		Map<Class<?>, Integer> orders = new LinkedHashMap<>();
		context.getBeansOfType(FilterRegistrationBean.class)
				.forEach((name, registration) -> orders.put(registration.getFilter().getClass(), registration.getOrder()));
		return orders;
	}

	@Test
	void thePreAuthenticationLimiterRunsBeforeEveryAuthenticationFilter() {
		Map<Class<?>, Integer> orders = orders();

		assertThat(orders).containsKeys(RateLimitFilter.class, AdminRateLimitFilter.class,
				PlatformAuthenticationFilter.class, ApiKeyAuthenticationFilter.class, CheckoutTokenFilter.class,
				CheckoutCorsPreflightFilter.class);
		int limiter = orders.get(RateLimitFilter.class);
		assertThat(limiter).isLessThan(orders.get(PlatformAuthenticationFilter.class))
				.isLessThan(orders.get(CheckoutCorsPreflightFilter.class)).isLessThan(orders.get(ApiKeyAuthenticationFilter.class))
				.isLessThan(orders.get(CheckoutTokenFilter.class));
	}

	@Test
	void theAdminLimiterRunsAfterThePlatformAuthenticationFilterAndSharesNoOrderWithAnyFilter() {
		Map<Class<?>, Integer> orders = orders();

		assertThat(orders.get(AdminRateLimitFilter.class)).isGreaterThan(orders.get(PlatformAuthenticationFilter.class));
		assertThat(orders.values().stream().filter(o -> o.equals(orders.get(AdminRateLimitFilter.class))).count())
				.isEqualTo(1);
		assertThat(orders.values().stream().filter(o -> o.equals(orders.get(RateLimitFilter.class))).count()).isEqualTo(1);
	}

	@Test
	void theExistingAuthenticationOrdersAreUnchanged() {
		Map<Class<?>, Integer> orders = orders();

		assertThat(orders.get(PlatformAuthenticationFilter.class)).isEqualTo(8);
		assertThat(orders.get(CheckoutCorsPreflightFilter.class)).isEqualTo(9);
		assertThat(orders.get(ApiKeyAuthenticationFilter.class)).isEqualTo(10);
		assertThat(orders.get(CheckoutTokenFilter.class)).isEqualTo(11);
	}
}
