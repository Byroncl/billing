package com.kodicia.billing.docs;

import com.scalar.maven.webmvc.ScalarWebMvcAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * scalar-webmvc 0.6.78 declares its auto-configuration, but under Spring Boot 4.1.1 it is not picked up from the
 * imports file, so it is imported explicitly. It stays conditional on {@code scalar.enabled}, which is bound to
 * {@code DOCS_ENABLED}.
 */
@Configuration(proxyBeanMethods = false)
@Import(ScalarWebMvcAutoConfiguration.class)
class ScalarConfig {
}
