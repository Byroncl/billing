package com.kodicia.billing.crypto;

import static com.kodicia.billing.crypto.KeyringFactoryTest.K0;
import static com.kodicia.billing.crypto.KeyringFactoryTest.K1;
import static com.kodicia.billing.crypto.KeyringFactoryTest.K2;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** The single place for encryption: v2 format, legacy compatibility, several keys, AAD binding, unknown key ids. */
@ExtendWith(OutputCaptureExtension.class)
class CredentialsCipherRotationTest {

	static final String PLAIN = "{\"apiKey\":\"sk_live_SENTINELSECRET\"}";

	/** The pre-rotation algorithm, see {@link LegacyCiphertexts}. */
	static String legacyEncrypt(String base64Key, String plaintext) {
		return LegacyCiphertexts.encrypt(base64Key, plaintext);
	}

	private static CredentialsCipher cipher(String extraKeys, String active) {
		return new CredentialsCipher(KeyringFactory.create(K0, extraKeys, active));
	}

	private static byte[] rawPayload(String v2) {
		return Base64.getDecoder().decode(v2.substring(v2.indexOf('.') + 1));
	}

	@Test
	void newWritesCarryTheActiveKeyIdAndTheDefaultIsK0() {
		CredentialsCipher onlyGatewayKey = new CredentialsCipher(K0);

		String encrypted = onlyGatewayKey.encrypt(PLAIN);

		assertThat(encrypted).startsWith("k0.").doesNotContain("SENTINEL");
		assertThat(onlyGatewayKey.activeKeyId()).isEqualTo("k0");
		assertThat(onlyGatewayKey.keyIds()).containsExactly("k0");
		assertThat(onlyGatewayKey.decrypt(encrypted)).isEqualTo(PLAIN);
		assertThat(rawPayload(encrypted)).hasSize(12 + PLAIN.getBytes(StandardCharsets.UTF_8).length + 16);
	}

	@Test
	void legacyValuesWrittenByTheCurrentAlgorithmDecryptWithOnlyTheGatewayKeyConfigured() {
		String legacy = legacyEncrypt(K0, PLAIN);

		assertThat(legacy).doesNotContain(".");
		assertThat(new CredentialsCipher(K0).decrypt(legacy)).isEqualTo(PLAIN);
	}

	@Test
	void legacyValuesOfEveryLengthDecryptWithK0() {
		CredentialsCipher cipher = new CredentialsCipher(K0);
		for (int len = 0; len <= 200; len++) {
			String plain = "x".repeat(len);
			assertThat(cipher.decrypt(legacyEncrypt(K0, plain))).isEqualTo(plain);
			assertThat(cipher.decrypt(cipher.encrypt(plain))).isEqualTo(plain);
		}
	}

	@Test
	void legacyValuesAlwaysUseK0EvenWhenAnotherKeyIsActive() {
		CredentialsCipher rotated = cipher("k1:" + K1, "k1");

		assertThat(rotated.decrypt(legacyEncrypt(K0, PLAIN))).isEqualTo(PLAIN);
		assertThat(CiphertextFormat.keyIdOf(rotated.encrypt(PLAIN))).contains("k1");
	}

	@Test
	void aMultiKeyKeyringDecryptsLegacyOldAndNewValues() {
		CredentialsCipher before = new CredentialsCipher(K0);
		String legacy = legacyEncrypt(K0, "legacy-plain");
		String underK0 = before.encrypt("k0-plain");
		CredentialsCipher after = cipher("k1:" + K1 + ",k2:" + K2, "k1");
		String underK1 = after.encrypt("k1-plain");
		String underK2 = cipher("k1:" + K1 + ",k2:" + K2, "k2").encrypt("k2-plain");

		assertThat(after.decrypt(legacy)).isEqualTo("legacy-plain");
		assertThat(after.decrypt(underK0)).isEqualTo("k0-plain");
		assertThat(after.decrypt(underK1)).isEqualTo("k1-plain");
		assertThat(after.decrypt(underK2)).isEqualTo("k2-plain");
		assertThat(underK1).startsWith("k1.");
		assertThat(underK2).startsWith("k2.");
		assertThat(after.keyIds()).containsExactly("k0", "k1", "k2");
		assertThat(after.activeKeyId()).isEqualTo("k1");
	}

	@Test
	void keyIdOfAndIsUnderActiveKeyDoNotDecrypt() {
		CredentialsCipher cipher = cipher("k1:" + K1, "k1");

		assertThat(cipher.keyIdOf("k1.QUJD")).contains("k1");
		assertThat(cipher.isUnderActiveKey("k1.QUJD")).isTrue();
		assertThat(cipher.isUnderActiveKey("k0.QUJD")).isFalse();
		assertThat(cipher.isUnderActiveKey(legacyEncrypt(K0, PLAIN))).isFalse();
		assertThat(cipher.keyIdOf(legacyEncrypt(K0, PLAIN))).isEmpty();
	}

	@Test
	void everyEncryptionUsesAFreshIv() {
		CredentialsCipher cipher = new CredentialsCipher(K0);

		assertThat(cipher.encrypt(PLAIN)).isNotEqualTo(cipher.encrypt(PLAIN));
		assertThat(java.util.Arrays.copyOf(rawPayload(cipher.encrypt(PLAIN)), 12))
				.isNotEqualTo(java.util.Arrays.copyOf(rawPayload(cipher.encrypt(PLAIN)), 12));
	}

	@Test
	void versionTwoValuesBindTheKeyIdAsAdditionalAuthenticatedData() throws Exception {
		String v2 = new CredentialsCipher(K0).encrypt(PLAIN);
		byte[] raw = rawPayload(v2);
		SecretKeySpec key = new SecretKeySpec(Base64.getDecoder().decode(K0), "AES");

		// With AAD = the key id bytes the value opens with the plain JCE API (this pins the documented format).
		Cipher withAad = Cipher.getInstance("AES/GCM/NoPadding");
		withAad.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, raw, 0, 12));
		withAad.updateAAD("k0".getBytes(StandardCharsets.UTF_8));
		assertThat(new String(withAad.doFinal(raw, 12, raw.length - 12), StandardCharsets.UTF_8)).isEqualTo(PLAIN);

		// Without AAD (the legacy way) it must NOT open.
		Cipher noAad = Cipher.getInstance("AES/GCM/NoPadding");
		noAad.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, raw, 0, 12));
		assertThatThrownBy(() -> noAad.doFinal(raw, 12, raw.length - 12)).isInstanceOf(AEADBadTagException.class);
	}

	@Test
	void swappingTheKeyIdPrefixOfAStoredValueIsDetectedEvenWhenBothIdsHoldTheSameKeyMaterial() {
		// Two ids deliberately configured with the same bytes: only the AAD can tell the prefixes apart.
		CredentialsCipher twins = cipher("k1:" + K0, "k1");
		String underK1 = twins.encrypt(PLAIN);
		String swapped = "k0." + underK1.substring("k1.".length());

		assertThat(twins.decrypt(underK1)).isEqualTo(PLAIN);
		assertThatThrownBy(() -> twins.decrypt(swapped)).isExactlyInstanceOf(IllegalStateException.class)
				.hasMessage("Credentials decryption failed");
	}

	@Test
	void aLegacyValueRelabelledAsVersionTwoIsRejected() {
		CredentialsCipher cipher = new CredentialsCipher(K0);
		String relabelled = "k0." + legacyEncrypt(K0, PLAIN);

		assertThatThrownBy(() -> cipher.decrypt(relabelled)).isExactlyInstanceOf(IllegalStateException.class)
				.hasMessage("Credentials decryption failed");
	}

	@Test
	void anUnknownKeyIdGivesTheFixedExceptionCarryingOnlyTheId() {
		String underK1 = cipher("k1:" + K1, "k1").encrypt(PLAIN);
		CredentialsCipher withoutK1 = new CredentialsCipher(K0);

		assertThatThrownBy(() -> withoutK1.decrypt(underK1)).isExactlyInstanceOf(UnknownKeyIdException.class)
				.isInstanceOf(IllegalStateException.class).hasMessage("Credentials encrypted with an unknown key id")
				.satisfies(e -> {
					assertThat(((UnknownKeyIdException) e).keyId()).isEqualTo("k1");
					assertThat(e.getMessage()).doesNotContain("SENTINEL").doesNotContain(underK1);
					assertThat(e.getCause()).isNull();
				});
	}

	@Test
	void aKnownIdWithDifferentMaterialIsACorruptValueNotAnUnknownKey() {
		String underK1 = cipher("k1:" + K1, "k1").encrypt(PLAIN);
		CredentialsCipher otherK1 = cipher("k1:" + K2, "k1");

		assertThatThrownBy(() -> otherK1.decrypt(underK1)).isExactlyInstanceOf(IllegalStateException.class)
				.hasMessage("Credentials decryption failed");
	}

	@Test
	void tamperedAndMalformedValuesKeepTodaysFixedFailure() {
		CredentialsCipher cipher = new CredentialsCipher(K0);
		byte[] raw = rawPayload(cipher.encrypt(PLAIN));
		raw[raw.length - 1] ^= 0x01;
		String tampered = "k0." + Base64.getEncoder().encodeToString(raw);
		byte[] legacyRaw = Base64.getDecoder().decode(legacyEncrypt(K0, PLAIN));
		legacyRaw[20] ^= 0x01;
		String tamperedLegacy = Base64.getEncoder().encodeToString(legacyRaw);

		for (String bad : new String[] { tampered, tamperedLegacy, "k0.", "k0.%%%", "k0.QUJD", "QUJD", "", "ABC.def",
				".AAAA", "k0.a.b" }) {
			assertThatThrownBy(() -> cipher.decrypt(bad)).isExactlyInstanceOf(IllegalStateException.class)
					.hasMessage("Credentials decryption failed");
		}
	}

	@Test
	void theValuesAndKeysNeverAppearInMessagesToStringOrLogs(CapturedOutput output) {
		CredentialsCipher cipher = cipher("k1:" + K1, "k1");
		String encrypted = cipher.encrypt(PLAIN);
		String raw = Base64.getEncoder().encodeToString(rawPayload(encrypted));

		assertThat(cipher.toString()).doesNotContain(K0).doesNotContain(K1).doesNotContain("SENTINEL");
		assertThatThrownBy(() -> new CredentialsCipher(K0).decrypt(encrypted)).satisfies(e -> {
			assertThat(e.toString()).doesNotContain("SENTINEL").doesNotContain(raw).doesNotContain(K0).doesNotContain(K1);
		});
		assertThatThrownBy(() -> cipher.decrypt("k1." + raw.substring(0, raw.length() - 4) + "AAAA"))
				.satisfies(e -> assertThat(e.toString()).doesNotContain("SENTINEL").doesNotContain(raw));
		assertThat(output.getAll()).doesNotContain("SENTINEL").doesNotContain(raw).doesNotContain(K0)
				.doesNotContain(K1);
	}

	@Test
	void theVersionTwoPrefixFitsTheNarrowestColumnsForTheLargestPlaintextsTheApplicationProduces() {
		// webhook_secret_encrypted VARCHAR(500): "whsec_" + 43 url-safe chars. token_encrypted VARCHAR(512): "chk_" + 43.
		CredentialsCipher longestId = new CredentialsCipher(KeyringFactory.create(K0, "abcdefgh:" + K1, "abcdefgh"));
		String webhookSecret = "whsec_" + "x".repeat(43);
		String token = "chk_" + "x".repeat(43);

		assertThat(longestId.encrypt(webhookSecret).length()).isLessThan(500);
		assertThat(longestId.encrypt(token).length()).isLessThan(512);
		// Even a 5x larger secret would still fit: the prefix is at most 9 characters.
		assertThat(longestId.encrypt("y".repeat(215)).length()).isLessThan(500);
	}
}
