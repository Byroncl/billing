package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.domain.AllowedIps;
import com.kodicia.billing.shared.DatabaseFailures;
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
	/** Fixed on purpose: never echoes the allowed list or the caller's address. */
	static final String FORBIDDEN_DETAIL = "Request not allowed from this address.";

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
		Optional<MerchantPrincipal> principal;
		try {
			principal = authenticator.authenticate(raw.strip());
		}
		catch (RuntimeException e) {
			DatabaseFailures.failClosed(request, response, e, "api-key lookup");
			return;
		}
		if (principal.isEmpty()) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, DETAIL);
			return;
		}
		MerchantPrincipal merchant = principal.get();
		// Client address is the container's remote address ONLY: X-Forwarded-For is spoofable and never parsed here.
		// Behind a proxy, set server.forward-headers-strategy so the container resolves the real client address.
		if (!merchant.allowedIps().isEmpty() && !AllowedIps.matches(merchant.allowedIps(), request.getRemoteAddr())) {
			ProblemResponses.write(request, response, HttpStatus.FORBIDDEN, FORBIDDEN_DETAIL);
			return;
		}
		try {
			authenticator.recordUse(merchant.apiKeyId());
		}
		catch (RuntimeException e) {
			DatabaseFailures.failClosed(request, response, e, "api-key use recording");
			return;
		}
		request.setAttribute(MerchantContext.ATTRIBUTE, merchant);
		chain.doFilter(request, response);
	}
}
