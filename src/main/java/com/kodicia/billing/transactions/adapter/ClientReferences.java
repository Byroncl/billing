package com.kodicia.billing.transactions.adapter;

import java.security.SecureRandom;

/**
 * Short, random client references for gateways whose own limit is smaller than our 36-char public ids. The length comes
 * from the provider ({@link PaymentGatewayAdapter#clientReferenceLength()}); the default alphabet is uppercase base32
 * (about 5 bits per character).
 */
public final class ClientReferences {

	/** Uppercase base32 alphabet: no look-alike digits and safe in URLs and logs. */
	public static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

	private static final SecureRandom RANDOM = new SecureRandom();

	private ClientReferences() {
	}

	/** {@code length} random characters of the base32 alphabet. */
	public static String generate(int length) {
		return generate(length, BASE32);
	}

	/** {@code length} random characters of {@code alphabet}. */
	public static String generate(int length, String alphabet) {
		if (length < 1) {
			throw new IllegalArgumentException("A client reference needs a positive length");
		}
		if (alphabet == null || alphabet.isEmpty()) {
			throw new IllegalArgumentException("A client reference needs a non-empty alphabet");
		}
		char[] ref = new char[length];
		for (int i = 0; i < length; i++) {
			ref[i] = alphabet.charAt(RANDOM.nextInt(alphabet.length()));
		}
		return new String(ref);
	}
}
