package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** {@code kodicia.ratelimit.enabled=false} removes every limit, even with tiny limits configured. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=false", "kodicia.ratelimit.ip.per-minute=1",
		"kodicia.ratelimit.login-ip.per-minute=1", "kodicia.ratelimit.merchant-key.per-minute=1",
		"kodicia.ratelimit.merchant-invalid-ip.per-minute=1", "kodicia.ratelimit.widget-token.per-minute=1",
		"kodicia.ratelimit.widget-ip.per-minute=1", "kodicia.ratelimit.webhook-key.per-minute=1",
		"kodicia.ratelimit.webhook-ip.per-minute=1", "kodicia.ratelimit.admin-user.per-minute=1" })
class RateLimitDisabledTest {

	@Autowired
	MockMvc mvc;
	@Autowired
	ApplicationContext context;

	@Test
	void noLimiterBeanExistsButTheStatsStayAvailableForTheObservabilityWiring() {
		assertThat(context.getBeanNamesForType(RateLimiterRegistry.class)).isEmpty();
		assertThat(context.getBeanNamesForType(RateLimitSweeper.class)).isEmpty();
		assertThat(context.getBeansOfType(FilterRegistrationBean.class).values())
				.noneMatch(r -> r.getFilter() instanceof RateLimitFilter || r.getFilter() instanceof AdminRateLimitFilter
							|| r.getFilter() instanceof TenantRateLimitFilter);
		assertThat(context.getBeansOfType(RateLimitStats.class)).hasSize(1);
	}

	@Test
	void everySurfaceIsAnsweredWithoutAnyLimitHoweverManyRequestsComeFromOneAddress() throws Exception {
		for (int i = 0; i < 60; i++) {
			for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
					get("/actuator/health"), get("/v3/api-docs/merchant"), get("/api/v1/unknown/x"),
					get("/api/v1/merchant/ping").header("X-API-Key", "kod_x"),
					get("/api/v1/checkout/session").header("X-Checkout-Token", "t").header("X-Public-Key", "p"),
					post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON).content("{}"),
					post("/api/v1/webhooks/payphone/k/NotificacionPago").contentType(MediaType.APPLICATION_JSON).content("{}"),
					get("/api/v1/tenants") }) {
				assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isNotEqualTo(429);
			}
		}
	}
}
