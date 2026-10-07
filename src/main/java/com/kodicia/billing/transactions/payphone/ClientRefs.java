package com.kodicia.billing.transactions.payphone;

import java.security.SecureRandom;

/**
 * Short client references for gateways whose own limit is smaller than our 36-char public ids (Payphone: 15 chars):
 * 14 random characters of the uppercase base32 alphabet (about 70 bits).
 */
public final class ClientRefs {

	/** Length of a generated reference; one below Payphone's 15-char limit. */
	public static final int LENGTH = 14;

	private static final char[] ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
	private static final SecureRandom RANDOM = new SecureRandom();

	private ClientRefs() {
	}

	public static String generate() {
		char[] ref = new char[LENGTH];
		for (int i = 0; i < LENGTH; i++) {
			ref[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
		}
		return new String(ref);
	}
}
