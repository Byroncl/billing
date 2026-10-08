package com.kodicia.billing.gateways.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class CredentialsCipherTest {

	static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
	static final String PLAIN = "{\"apiKey\":\"sk_live_SUPERSECRET\"}";

	private final CredentialsCipher cipher = new CredentialsCipher(KEY);

	@Test
	void roundTripReturnsOriginalPlaintext() {
		assertThat(cipher.decrypt(cipher.encrypt(PLAIN))).isEqualTo(PLAIN);
	}

	@Test
	void ciphertextIsNotPlaintextAndPrependsRandom12ByteIvWith16ByteTag() {
		String encrypted = cipher.encrypt(PLAIN);

		assertThat(encrypted).doesNotContain("SUPERSECRET").doesNotContain("sk_live");
		// Key rotation (T37a) changed the format of NEW writes: they carry the "<keyId>." prefix ("k0." by default).
		assertThat(encrypted).startsWith("k0.");
		byte[] raw = Base64.getDecoder().decode(encrypted.substring("k0.".length()));
		assertThat(raw).hasSize(12 + PLAIN.getBytes(StandardCharsets.UTF_8).length + 16);
	}

	@Test
	void sameInputYieldsDifferentCiphertextBecauseIvIsRandom() {
		assertThat(cipher.encrypt(PLAIN)).isNotEqualTo(cipher.encrypt(PLAIN));
	}

	@Test
	void tamperedCiphertextIsRejectedWithoutLeakingContent() {
		byte[] raw = Base64.getDecoder().decode(cipher.encrypt(PLAIN).substring("k0.".length()));
		raw[raw.length - 1] ^= 0x01;
		String tampered = "k0." + Base64.getEncoder().encodeToString(raw);

		assertThatThrownBy(() -> cipher.decrypt(tampered)).isInstanceOf(IllegalStateException.class)
				.hasMessageNotContaining("SUPERSECRET");
	}

	@Test
	void decryptWithAnotherKeyFails() {
		String encrypted = cipher.encrypt(PLAIN);
		String otherKey = Base64.getEncoder().encodeToString("ABCDEFGHIJKLMNOPQRSTUVWXYZ012345".getBytes());

		assertThatThrownBy(() -> new CredentialsCipher(otherKey).decrypt(encrypted))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void rejectsMissingOrMalformedOrWrongSizedKeysWithoutEchoingTheKey() {
		String shortKey = Base64.getEncoder().encodeToString("too-short".getBytes());
		for (String bad : new String[] { null, "", "   ", "%%%not-base64%%%", shortKey }) {
			assertThatThrownBy(() -> new CredentialsCipher(bad)).isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("GATEWAY_CREDENTIALS_KEY")
					.satisfies(e -> {
						if (bad != null && !bad.isBlank()) {
							assertThat(e.getMessage()).doesNotContain(bad);
						}
					});
		}
	}

	@Test
	void toStringNeverExposesKeyMaterial() {
		assertThat(cipher.toString()).doesNotContain(KEY);
	}
}
