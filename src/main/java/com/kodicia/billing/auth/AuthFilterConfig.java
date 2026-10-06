package com.kodicia.billing.auth;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the authentication filters. Declared as registrations (not scanned components) so that
 * controller slice tests are unaffected; the filters decide by path themselves.
 */
@Configuration(proxyBeanMethods = false)
class AuthFilterConfig {

	@Bean
	FilterRegistrationBean<ApiKeyAuthenticationFilter> apiKeyAuthenticationFilter(ApiKeyAuthenticator authenticator) {
		FilterRegistrationBean<ApiKeyAuthenticationFilter> bean = new FilterRegistrationBean<>(
				new ApiKeyAuthenticationFilter(authenticator));
		bean.setOrder(10);
		return bean;
	}

	/** Before the token filter: a preflight carries no token. */
	@Bean
	FilterRegistrationBean<CheckoutCorsPreflightFilter> checkoutCorsPreflightFilter() {
		FilterRegistrationBean<CheckoutCorsPreflightFilter> bean = new FilterRegistrationBean<>(
				new CheckoutCorsPreflightFilter());
		bean.setOrder(9);
		return bean;
	}

	@Bean
	FilterRegistrationBean<CheckoutTokenFilter> checkoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup,
			ObjectProvider<CheckoutOriginPolicy> originPolicy) {
		FilterRegistrationBean<CheckoutTokenFilter> bean = new FilterRegistrationBean<>(
				new CheckoutTokenFilter(lookup, originPolicy));
		bean.setOrder(11);
		return bean;
	}
}
