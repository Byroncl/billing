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

	/**
	 * Tenant portal authentication. Appended after the existing chain (platform 8, preflight 9, api key 10, checkout token 11,
	 * admin limiter 12, platform permission 13) with its own numbers 14 (this filter), 15 (per tenant user limiter, see
	 * {@code RateLimitConfig}) and 16 (tenant permission check, see {@code PermissionEnforcementConfig}). The tenant prefix
	 * {@code /api/v1/tenant} is disjoint from every prefix of the other filters, so no request meets two of them and the order
	 * between the areas does not matter; within the area the order is the one that matters: the pre-authentication limiter (5)
	 * first, then who the caller is (14), then how often it calls (15), then what it may do (16).
	 */
	static final int TENANT_ORDER = 14;

	@Bean
	FilterRegistrationBean<TenantAuthenticationFilter> tenantAuthenticationFilter(
			ObjectProvider<AccessTokenVerifier> verifier, ObjectProvider<TenantUserLookup> users,
			ObjectProvider<TenantCors> cors) {
		FilterRegistrationBean<TenantAuthenticationFilter> bean = new FilterRegistrationBean<>(
				new TenantAuthenticationFilter(verifier, users, cors));
		bean.setOrder(TENANT_ORDER);
		return bean;
	}

	/** Before the tenant authentication: a preflight carries no token. Disjoint from the checkout preflight (9) by path. */
	@Bean
	FilterRegistrationBean<TenantCorsPreflightFilter> tenantCorsPreflightFilter() {
		FilterRegistrationBean<TenantCorsPreflightFilter> bean = new FilterRegistrationBean<>(new TenantCorsPreflightFilter());
		bean.setOrder(9);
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
