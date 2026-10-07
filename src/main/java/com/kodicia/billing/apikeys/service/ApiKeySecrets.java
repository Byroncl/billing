package com.kodicia.billing.apikeys.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/**
 * Generates API key secrets (256-bit, URL-safe) and hashes them with SHA-256 (high-entropy: no BCrypt needed), and the
 * paired public keys (not secret).
 */
@Component
public class ApiKeySecrets {

	static final String PREFIX = "kod_";
	static final String PUBLIC_KEY_PREFIX = "kod_pk_";
	static final int PUBLIC_KEY_BYTES = 18;
	static final int SECRET_BYTES = 32;
	static final int KEY_PREFIX_LENGTH = 12;

	private final SecureRandom random = new SecureRandom();

	public GeneratedSecret generate() {
		byte[] bytes = new byte[SECRET_BYTES];
		random.nextBytes(bytes);
		String secret = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		return new GeneratedSecret(secret, secret.substring(0, KEY_PREFIX_LENGTH), hash(secret));
	}

	/**
	 * A new public (publishable) key: {@code kod_pk_} plus 24 random base64url characters (18 random bytes = 144 bits from
	 * {@link SecureRandom}). It is NOT a secret and is stored in clear; unguessability only keeps keys from being
	 * enumerated, collisions are prevented by the UNIQUE column.
	 */
	public String generatePublicKey() {
		byte[] bytes = new byte[PUBLIC_KEY_BYTES];
		random.nextBytes(bytes);
		return PUBLIC_KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** SHA-256 of the secret as lowercase hex (64 chars). */
	public static String hash(String secret) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 not available", e);
		}
	}

	public record GeneratedSecret(String secret, String prefix, String hash) {

		/** Never print the secret or its hash. */
		@Override
		public String toString() {
			return "GeneratedSecret[prefix=" + prefix + "]";
		}
	}
}
