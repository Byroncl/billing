package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The v2 ciphertext format {@code <keyId>.<base64>} and its unambiguous detection against legacy values. */
class CiphertextFormatTest {

	private static final SecureRandom RANDOM = new SecureRandom();

	private static String randomBase64(int bytes) {
		byte[] raw = new byte[bytes];
		RANDOM.nextBytes(raw);
		return Base64.getEncoder().encodeToString(raw);
	}

	@Test
	void formatThenParseRoundTripsForIdsOfOneAndEightCharacters() {
		byte[] payload = new byte[40];
		RANDOM.nextBytes(payload);
		for (String id : new String[] { "k0", "a", "z", "9", "abcdefgh", "k1", "20260101" }) {
			String value = CiphertextFormat.format(id, payload);

			assertThat(value).isEqualTo(id + "." + Base64.getEncoder().encodeToString(payload));
			CiphertextFormat.Parsed parsed = CiphertextFormat.parse(value);
			assertThat(parsed.kind()).isEqualTo(CiphertextFormat.Kind.V2);
			assertThat(parsed.keyId()).isEqualTo(id);
			assertThat(Base64.getDecoder().decode(parsed.payload())).isEqualTo(payload);
			assertThat(CiphertextFormat.keyIdOf(value)).isEqualTo(Optional.of(id));
		}
	}

	@Test
	void everyLegacyValueIsLegacyWhateverItsLengthOrAlphabetCharacters() {
		for (int bytes = 28; bytes <= 400; bytes++) {
			String legacy = randomBase64(bytes);

			CiphertextFormat.Parsed parsed = CiphertextFormat.parse(legacy);
			assertThat(parsed.kind()).as("legacy value of %d bytes: %s", bytes, "(redacted)")
					.isEqualTo(CiphertextFormat.Kind.LEGACY);
			assertThat(parsed.keyId()).isNull();
			assertThat(CiphertextFormat.keyIdOf(legacy)).isEmpty();
			assertThat(CiphertextFormat.isUnderKey(legacy, "k0")).isFalse();
		}
	}

	@Test
	void aDotInTheWrongPlaceIsMalformedNeverLegacyAndNeverAKnownKey() {
		for (String bad : new String[] { ".AAAA", "K0.AAAA", "k-0.AAAA", "k_0.AAAA", "abcdefghi.AAAA", "k0.", "k0.a.b",
				"k0.%%%", "AAAA.k0", "k 0.AAAA", " k0.AAAA", "k0 .AAAA", "..", "k0..AAAA" }) {
			CiphertextFormat.Parsed parsed = CiphertextFormat.parse(bad);

			assertThat(parsed.kind()).as("value %s", bad).isEqualTo(CiphertextFormat.Kind.MALFORMED);
			assertThat(parsed.keyId()).isNull();
			assertThat(CiphertextFormat.keyIdOf(bad)).isEmpty();
			assertThat(CiphertextFormat.isUnderKey(bad, "k0")).isFalse();
		}
	}

	@Test
	void aLowercaseAlphanumericPrefixBeforeADotIsAVersionTwoIdEvenIfItLooksLikeBase64() {
		// By design: standard base64 never contains a dot, so a dot at index 1..8 after [a-z0-9] means v2.
		assertThat(CiphertextFormat.keyIdOf("abcd.QUJD")).contains("abcd");
	}

	@Test
	void isUnderKeyMatchesTheWholeIdNotAPrefixOfIt() {
		String value = "k0.QUJDREVGRw==";

		assertThat(CiphertextFormat.isUnderKey(value, "k0")).isTrue();
		assertThat(CiphertextFormat.isUnderKey(value, "k")).isFalse();
		assertThat(CiphertextFormat.isUnderKey(value, "k01")).isFalse();
		assertThat(CiphertextFormat.isUnderKey("k01.QUJDREVGRw==", "k0")).isFalse();
		assertThat(CiphertextFormat.isUnderKey(value, "k1")).isFalse();
	}

	@Test
	void keyIdPatternAcceptsOnlyOneToEightLowercaseAlphanumerics() {
		for (String ok : new String[] { "a", "k0", "k1", "abcdefgh", "12345678", "0" }) {
			assertThat(CiphertextFormat.isValidKeyId(ok)).as(ok).isTrue();
		}
		for (String bad : new String[] { "", " ", "K1", "k-1", "k_1", "abcdefghi", "k 1", "k.1", "k1\n", "é" }) {
			assertThat(CiphertextFormat.isValidKeyId(bad)).as("[" + bad + "]").isFalse();
		}
		assertThat(CiphertextFormat.isValidKeyId(null)).isFalse();
		assertThat(CiphertextFormat.LEGACY_KEY_ID).isEqualTo("k0");
	}

	@Test
	void theLongestPossiblePrefixAddsAtMostNineCharacters() {
		String value = CiphertextFormat.format("abcdefgh", new byte[] { 1, 2, 3 });

		assertThat(value.length() - Base64.getEncoder().encodeToString(new byte[] { 1, 2, 3 }).length())
				.isEqualTo(CiphertextFormat.MAX_PREFIX_LENGTH).isEqualTo(9);
	}
}
