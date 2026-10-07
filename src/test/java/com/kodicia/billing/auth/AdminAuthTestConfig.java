package com.kodicia.billing.auth;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * For existing full-stack tests that exercise the admin API and are not about authentication: every MockMvc request
 * to a protected prefix that carries no {@code Authorization} header gets a valid platform bearer token of the
 * seeded admin (see {@link AdminTokens}). Requests to any other path, and requests that set their own
 * {@code Authorization}, are left exactly as written. Tests about authentication import {@link AdminTokens} only.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(AdminTokens.class)
public class AdminAuthTestConfig {

	@Bean
	MockMvcBuilderCustomizer adminAuthorizationCustomizer(AdminTokens tokens) {
		return builder -> builder.defaultRequest(MockMvcRequestBuilders.get("/").with(request -> {
			String path = request.getRequestURI();
			boolean admin = PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream()
					.anyMatch(prefix -> path.equals(prefix) || path.startsWith(prefix + "/"));
			if (admin && request.getHeader(HttpHeaders.AUTHORIZATION) == null) {
				request.addHeader(HttpHeaders.AUTHORIZATION, tokens.bearer());
			}
			return request;
		}));
	}
}
