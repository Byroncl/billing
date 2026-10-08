package com.kodicia.billing.ratelimit;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Turns a raw subject (client address, API key, checkout token, notification key, platform user id, e-mail) into the
 * opaque string the limiter keeps in memory, so a heap dump, a log or a response never shows the subject itself.
 *
 * <p>The result is the first 128 bits of {@code SHA-256(subject)}, or of {@code HMAC-SHA256(pepper, subject)} when
 * {@code kodicia.ratelimit.pepper} is configured, as unpadded base64url (22 characters). 128 bits are plenty for a
 * lookup key (a collision needs about 2^64 subjects) and halve the memory of every bucket key.
 *
 * <p><b>Pepper tradeoff.</b> Without a pepper the key is a plain hash: nothing readable, but whoever can read the heap
 * AND guess a low-entropy subject (an IPv4 address, an e-mail) can confirm the guess by hashing it. With a pepper that
 * confirmation needs the pepper too. The pepper is separate key material on purpose: never {@code JWT_SECRET} or
 * {@code GATEWAY_CREDENTIALS_KEY}, so leaking or rotating one never affects the others (rotating the pepper only resets
 * the in-memory buckets).
 */
public class SubjectHasher {

	private static final int KEY_BYTES = 16;

	private final byte[] pepper;

	/** @param pepper the secret to key the hash with; {@code null} or empty means a plain SHA-256 */
	public SubjectHasher(byte[] pepper) {
		this.pepper = pepper == null || pepper.length == 0 ? null : pepper.clone();
	}

	public String hash(String subject) {
		if (subject == null) {
			throw new IllegalArgumentException("subject must not be null");
		}
		byte[] input = subject.getBytes(StandardCharsets.UTF_8);
		byte[] digest;
		try {
			if (pepper == null) {
				digest = MessageDigest.getInstance("SHA-256").digest(input);
			}
			else {
				Mac mac = Mac.getInstance("HmacSHA256");
				mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
				digest = mac.doFinal(input);
			}
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("SHA-256 is not available", e);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, KEY_BYTES));
	}

	/** True when a pepper keys the hash. */
	public boolean peppered() {
		return pepper != null;
	}
}
