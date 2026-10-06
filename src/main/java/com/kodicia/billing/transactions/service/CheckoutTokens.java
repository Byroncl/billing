package com.kodicia.billing.transactions.service;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

/** Generates one-time checkout tokens (256-bit, URL-safe) and their SHA-256 hash (the only persisted form). */
@Component
public class CheckoutTokens {

	static final String PREFIX = "chk_";
	static final int TOKEN_BYTES = 32;

	private final SecureRandom random = new SecureRandom();

	public GeneratedToken generate() {
		byte[] bytes = new byte[TOKEN_BYTES];
		random.nextBytes(bytes);
		String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		return new GeneratedToken(token, ApiKeySecrets.hash(token));
	}

	public record GeneratedToken(String token, String hash) {

		/** Never print the token or its hash. */
		@Override
		public String toString() {
			return "GeneratedToken[]";
		}
	}
}
