package com.kodicia.billing.roles;

import com.kodicia.billing.roles.service.EffectivePermissionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Registers the platform permission filter. Declared as a registration (not a scanned component, not a
 * {@code WebMvcConfigurer} or interceptor) so that controller slice tests are unaffected, exactly like the authentication
 * filters in {@code AuthFilterConfig} and the limiters in {@code RateLimitConfig}.
 */
@Configuration(proxyBeanMethods = false)
class PermissionEnforcementConfig {

	/**
	 * After the platform authentication filter (8) and after the per platform user limiter (12), on its own number.
	 * After the authentication filter: only an authenticated platform user is ever checked, so the 401 and the tenant
	 * token 403 stay exactly as they were. After the limiter on purpose: every check is one database statement, and the
	 * limiter (per user, 600 per minute) is what stops a flood of requests, forbidden ones included, from turning into a
	 * flood of statements; a rate limited caller is answered 429 before it costs a lookup.
	 */
	static final int ORDER = 13;

	/**
	 * After the tenant authentication filter (14) and after the per tenant user limiter (15), for the same two reasons as
	 * {@link #ORDER}: only an authenticated tenant user is ever checked, and the limiter is what keeps a flood of forbidden
	 * requests from becoming a flood of permission statements.
	 */
	static final int TENANT_ORDER = 16;

	@Bean
	FilterRegistrationBean<TenantPermissionEnforcementFilter> tenantPermissionEnforcementFilter(
			@Qualifier("requestMappingHandlerMapping") ObjectProvider<RequestMappingHandlerMapping> mapping,
			ObjectProvider<EffectivePermissionService> permissions) {
		FilterRegistrationBean<TenantPermissionEnforcementFilter> bean = new FilterRegistrationBean<>(
				new TenantPermissionEnforcementFilter(mapping::getIfAvailable, permissions::getIfAvailable));
		bean.setOrder(TENANT_ORDER);
		return bean;
	}

	@Bean
	FilterRegistrationBean<PermissionEnforcementFilter> permissionEnforcementFilter(
			@Qualifier("requestMappingHandlerMapping") ObjectProvider<RequestMappingHandlerMapping> mapping,
			ObjectProvider<EffectivePermissionService> permissions) {
		FilterRegistrationBean<PermissionEnforcementFilter> bean = new FilterRegistrationBean<>(
				new PermissionEnforcementFilter(mapping::getIfAvailable, permissions::getIfAvailable));
		bean.setOrder(ORDER);
		return bean;
	}
}
