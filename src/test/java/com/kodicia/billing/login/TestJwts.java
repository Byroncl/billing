package com.kodicia.billing.login;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Test-only forger: builds compact JWTs by hand (no JWT library) so tests control every byte of the header, the
 * payload and the signature, including deliberately malformed or malicious ones.
 */
public final class TestJwts {

	/** Same value as {@code kodicia.auth.jwt-secret} in the test properties (base64 of 40 bytes). */
	public static final String TEST_SECRET_BASE64 = "a29kaWNpYS10ZXN0LWp3dC1zZWNyZXQtMDEyMzQ1Njc4OWFiY2RlZg==";
	public static final byte[] TEST_SECRET = Base64.getDecoder().decode(TEST_SECRET_BASE64);
	public static final byte[] OTHER_SECRET = "another-secret-another-secret-another-secret!!"
			.getBytes(StandardCharsets.UTF_8);

	private TestJwts() {
	}

	/** Claims of a valid platform token issued at {@code now} for one hour. */
	public static Map<String, Object> platformClaims(UUID subject, Instant now) {
		Map<String, Object> claims = new LinkedHashMap<>();
		claims.put("iss", "kodicia-billing");
		claims.put("sub", subject.toString());
		claims.put("kind", "platform");
		claims.put("iat", now.getEpochSecond());
		claims.put("exp", now.plusSeconds(3600).getEpochSecond());
		claims.put("jti", UUID.randomUUID().toString());
		return claims;
	}

	public static Map<String, Object> tenantClaims(UUID subject, UUID tenant, Instant now) {
		Map<String, Object> claims = platformClaims(subject, now);
		claims.put("kind", "tenant");
		claims.put("tid", tenant.toString());
		return claims;
	}

	public static String header(String alg) {
		return "{\"alg\":\"" + alg + "\",\"typ\":\"JWT\"}";
	}

	/** Correctly signed with HMAC-SHA256 using {@code key}, whatever the header claims. */
	public static String forge(String headerJson, Map<String, Object> claims, byte[] key) {
		String signingInput = b64(headerJson) + "." + b64(json(claims));
		return signingInput + "." + b64(hmac("HmacSHA256", key, signingInput));
	}

	/** Header says {@code alg}, signed with the matching HMAC when it is an HS* one, else with HS256. */
	public static String signed(String alg, Map<String, Object> claims, byte[] key) {
		String signingInput = b64(header(alg)) + "." + b64(json(claims));
		String mac = switch (alg) {
			case "HS384" -> "HmacSHA384";
			case "HS512" -> "HmacSHA512";
			default -> "HmacSHA256";
		};
		return signingInput + "." + b64(hmac(mac, key, signingInput));
	}

	public static String hs256(Map<String, Object> claims, byte[] key) {
		return signed("HS256", claims, key);
	}

	/** Three segments with an empty signature, as an unsecured JWT is usually presented to a verifier. */
	public static String unsecured(String alg, Map<String, Object> claims) {
		return b64(header(alg)) + "." + b64(json(claims)) + ".";
	}

	/** Replaces the payload of a valid token and keeps the original (now invalid) signature. */
	public static String withPayload(String token, Map<String, Object> claims) {
		String[] parts = token.split("\\.");
		return parts[0] + "." + b64(json(claims)) + "." + parts[2];
	}

	public static String json(Map<String, Object> claims) {
		StringBuilder sb = new StringBuilder("{");
		boolean first = true;
		for (Map.Entry<String, Object> e : claims.entrySet()) {
			if (!first) {
				sb.append(',');
			}
			first = false;
			sb.append('"').append(e.getKey()).append("\":");
			Object v = e.getValue();
			if (v instanceof Number) {
				sb.append(v);
			} else {
				sb.append('"').append(v).append('"');
			}
		}
		return sb.append('}').toString();
	}

	public static String b64(String value) {
		return b64(value.getBytes(StandardCharsets.UTF_8));
	}

	public static String b64(byte[] value) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
	}

	private static byte[] hmac(String algorithm, byte[] key, String data) {
		try {
			Mac mac = Mac.getInstance(algorithm);
			mac.init(new SecretKeySpec(key, algorithm));
			return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
