package com.kodicia.billing.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticates {@code /api/v1/merchant/**} with the {@code X-API-Key} header. Scope checks live in endpoints. */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-API-Key";
	static final String PREFIX = "/api/v1/merchant";
	static final int MAX_KEY_LENGTH = 256;
	static final String DETAIL = "Missing or invalid API key.";

	private final ApiKeyAuthenticator authenticator;

	public ApiKeyAuthenticationFilter(ApiKeyAuthenticator authenticator) {
		this.authenticator = authenticator;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !RequestPaths.isUnder(request, PREFIX);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String raw = request.getHeader(HEADER);
		if (raw == null || raw.isBlank() || raw.length() > MAX_KEY_LENGTH) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, DETAIL);
			return;
		}
		Optional<MerchantPrincipal> principal = authenticator.authenticate(raw.strip());
		if (principal.isEmpty()) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, DETAIL);
			return;
		}
		request.setAttribute(MerchantContext.ATTRIBUTE, principal.get());
		chain.doFilter(request, response);
	}
}
