package com.kodicia.billing.auth;

import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the authentication filters. Declared as registrations (not scanned components) so that
 * controller slice tests are unaffected; the filters decide by path themselves.
 */
@Configuration(proxyBeanMethods = false)
class AuthFilterConfig {

	/** First of the authentication filters: protects the admin prefixes with a platform bearer token. */
	@Bean
	FilterRegistrationBean<PlatformAuthenticationFilter> platformAuthenticationFilter(
			ObjectProvider<AccessTokenVerifier> verifier, ObjectProvider<PlatformUserLookup> users) {
		FilterRegistrationBean<PlatformAuthenticationFilter> bean = new FilterRegistrationBean<>(
				new PlatformAuthenticationFilter(verifier, users));
		bean.setOrder(8);
		return bean;
	}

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
			ObjectProvider<PublicKeyLookup> publicKeys, ObjectProvider<CheckoutOriginPolicy> originPolicy,
			@Value("${kodicia.checkout.result-window:30m}") Duration resultWindow) {
		FilterRegistrationBean<CheckoutTokenFilter> bean = new FilterRegistrationBean<>(
				new CheckoutTokenFilter(lookup, publicKeys, originPolicy, resultWindow));
		bean.setOrder(11);
		return bean;
	}
}
