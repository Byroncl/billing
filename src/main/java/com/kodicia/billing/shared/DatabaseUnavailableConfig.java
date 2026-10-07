package com.kodicia.billing.shared;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Puts {@link DatabaseUnavailableResolver} ahead of the {@code @ControllerAdvice} resolution. */
@Configuration(proxyBeanMethods = false)
class DatabaseUnavailableConfig implements WebMvcConfigurer {

	@Override
	public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
		resolvers.add(0, new DatabaseUnavailableResolver());
	}
}
