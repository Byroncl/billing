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

	@Bean
	FilterRegistrationBean<CheckoutTokenFilter> checkoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup) {
		FilterRegistrationBean<CheckoutTokenFilter> bean = new FilterRegistrationBean<>(
				new CheckoutTokenFilter(lookup));
		bean.setOrder(11);
		return bean;
	}
}
