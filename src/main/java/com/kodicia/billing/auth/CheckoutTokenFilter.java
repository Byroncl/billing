package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticates {@code /api/v1/checkout/**} with the {@code X-Checkout-Token} header. */
public class CheckoutTokenFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Checkout-Token";
	static final String PREFIX = "/api/v1/checkout";
	static final int MAX_TOKEN_LENGTH = 256;
	static final String UNAUTHORIZED = "Missing or invalid checkout token.";
	static final String GONE = "The checkout session has expired or is no longer open.";

	private final ObjectProvider<CheckoutSessionLookup> lookup;
	private final Clock clock = Clock.systemUTC();

	public CheckoutTokenFilter(ObjectProvider<CheckoutSessionLookup> lookup) {
		this.lookup = lookup;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !RequestPaths.isUnder(request, PREFIX);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String raw = request.getHeader(HEADER);
		CheckoutSessionLookup sessions = lookup.getIfAvailable();
		if (raw == null || raw.isBlank() || raw.length() > MAX_TOKEN_LENGTH || sessions == null) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
			return;
		}
		Optional<CheckoutSessionAccess> found = sessions.findByTokenHash(ApiKeySecrets.hash(raw.strip()));
		if (found.isEmpty()) {
			ProblemResponses.write(request, response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
			return;
		}
		CheckoutSessionAccess session = found.get();
		if (session.state() != CheckoutSessionAccess.State.OPEN || session.isExpired(clock.instant())) {
			ProblemResponses.write(request, response, HttpStatus.GONE, GONE);
			return;
		}
		request.setAttribute(CheckoutContext.ATTRIBUTE, session);
		chain.doFilter(request, response);
	}
}
