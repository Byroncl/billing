package com.kodicia.billing.observability;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers the request-id filter (a registration, not a scanned component, so controller slice tests are unaffected). */
@Configuration(proxyBeanMethods = false)
class ObservabilityConfig {

	/** Before every authentication filter (orders 8 to 11), so their error answers carry the header too. */
	@Bean
	FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
		FilterRegistrationBean<RequestIdFilter> bean = new FilterRegistrationBean<>(new RequestIdFilter());
		bean.setOrder(5);
		return bean;
	}
}
