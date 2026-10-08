package com.kodicia.billing.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A faithful copy of the pre-rotation algorithm (what the application wrote before T37): base64(IV[12] || ciphertext ||
 * tag[16]), no prefix and no additional authenticated data. Test fixture for backward compatibility.
 */
public final class LegacyCiphertexts {

	/** The key the test configuration uses as GATEWAY_CREDENTIALS_KEY. */
	public static final String TEST_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

	private LegacyCiphertexts() {
	}

	/** A valid v2 value under key id {@code k7}, which no test keyring contains (so decryption must say unknown key). */
	public static String underUnknownKey(String plaintext) {
		String k7 = Base64.getEncoder().encodeToString("unknown-key-k7-0123456789abcdefg".getBytes(StandardCharsets.UTF_8));
		return new com.kodicia.billing.gateways.service.CredentialsCipher(KeyringFactory.create(TEST_KEY, "k7:" + k7, "k7"))
				.encrypt(plaintext);
	}

	public static String encrypt(String base64Key, String plaintext) {
		try {
			byte[] iv = new byte[12];
			new SecureRandom().nextBytes(iv);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(base64Key), "AES"),
					new GCMParameterSpec(128, iv));
			byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
			return Base64.getEncoder()
					.encodeToString(ByteBuffer.allocate(12 + encrypted.length).put(iv).put(encrypted).array());
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
