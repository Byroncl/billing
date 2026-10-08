package com.kodicia.billing.gateways.service;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Generates the endpoint key of a provider notification URL: 32 random bytes (256 bits) from a {@link SecureRandom}, encoded as
 * unpadded base64url, so 43 URL-safe characters that need no escaping in a path.
 */
public final class NotificationKeys {

	/** Length of a generated key. */
	public static final int LENGTH = 43;

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final int BYTES = 32;

	private NotificationKeys() {
	}

	public static String generate() {
		byte[] bytes = new byte[BYTES];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
