package com.kodicia.billing.transactions.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs webhook bodies: {@code Kodicia-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of "<t>.<raw body>">}. The
 * signature is computed over the exact bytes that are sent. Verification compares in constant time.
 */
public final class WebhookSigner {

	private static final String ALGORITHM = "HmacSHA256";

	private WebhookSigner() {
	}

	public static String header(String secret, long timestampSeconds, byte[] body) {
		if (secret == null || secret.isEmpty()) {
			throw new IllegalArgumentException("A signing secret is required");
		}
		return "t=" + timestampSeconds + ",v1="
				+ hmacSha256Hex(secret.getBytes(StandardCharsets.UTF_8), signedPayload(timestampSeconds, body));
	}

	/** True when the header carries a valid signature for {@code body} under {@code secret}. */
	public static boolean verify(String secret, String header, byte[] body) {
		if (secret == null || secret.isEmpty() || header == null || body == null) {
			return false;
		}
		String timestamp = null;
		String signature = null;
		for (String part : header.split(",")) {
			if (part.startsWith("t=")) {
				timestamp = part.substring(2);
			}
			else if (part.startsWith("v1=")) {
				signature = part.substring(3);
			}
		}
		if (timestamp == null || signature == null || timestamp.isEmpty() || timestamp.length() > 18
				|| !timestamp.chars().allMatch(c -> c >= '0' && c <= '9')) {
			return false;
		}
		String expected = hmacSha256Hex(secret.getBytes(StandardCharsets.UTF_8),
				signedPayload(Long.parseLong(timestamp), body));
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
				signature.getBytes(StandardCharsets.US_ASCII));
	}

	public static String hmacSha256Hex(byte[] key, byte[] data) {
		try {
			Mac mac = Mac.getInstance(ALGORITHM);
			mac.init(new SecretKeySpec(key, ALGORITHM));
			return HexFormat.of().formatHex(mac.doFinal(data));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("Webhook signing failed");
		}
	}

	private static byte[] signedPayload(long timestampSeconds, byte[] body) {
		byte[] prefix = (timestampSeconds + ".").getBytes(StandardCharsets.US_ASCII);
		byte[] all = new byte[prefix.length + body.length];
		System.arraycopy(prefix, 0, all, 0, prefix.length);
		System.arraycopy(body, 0, all, prefix.length, body.length);
		return all;
	}
}
