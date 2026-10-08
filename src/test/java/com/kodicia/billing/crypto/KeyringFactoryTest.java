package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Keyring construction and startup validation: fixed messages, never echoing a configured value. */
class KeyringFactoryTest {

	static final String K0 = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
	static final String K1 = Base64.getEncoder().encodeToString("ABCDEFGHIJKLMNOPQRSTUVWXYZ012345".getBytes());
	static final String K2 = Base64.getEncoder().encodeToString("zyxwvutsrqponmlkjihgfedcba987654".getBytes());

	static final String LEGACY_INVALID = "GATEWAY_CREDENTIALS_KEY must be a base64-encoded 32-byte key";
	static final String KEYS_MALFORMED = "kodicia.crypto.keys must be a comma-separated list of id:base64 entries";
	static final String KEY_INVALID = "Every key in kodicia.crypto.keys must be a base64-encoded 32-byte key";
	static final String ID_INVALID = "Key ids must match [a-z0-9]{1,8} and cannot be legacy or unknown";
	static final String ID_DUPLICATE = "Key ids in kodicia.crypto.keys must be unique";
	static final String ID_RESERVED = "Key id k0 is reserved for GATEWAY_CREDENTIALS_KEY";
	static final String ACTIVE_MISSING = "kodicia.crypto.active-key-id must name a configured key";

	private static void rejects(String legacy, String keys, String active, String message, String... mustNotEcho) {
		assertThatThrownBy(() -> KeyringFactory.create(legacy, keys, active)).isInstanceOf(InvalidKeyringException.class)
				.isInstanceOf(IllegalStateException.class).hasMessage(message).satisfies(e -> {
					for (String secret : mustNotEcho) {
						assertThat(e.getMessage()).doesNotContain(secret);
					}
				});
	}

	@Test
	void onlyTheGatewayCredentialsKeyDefinesK0AsTheActiveKey() {
		Keyring keyring = KeyringFactory.create(K0, "", "k0");

		assertThat(keyring.ids()).containsExactly("k0");
		assertThat(keyring.activeId()).isEqualTo("k0");
		assertThat(keyring.contains("k0")).isTrue();
		assertThat(keyring.contains("k1")).isFalse();
	}

	@Test
	void nullOrBlankKeysAndActiveIdFallBackToTodaysDefaults() {
		for (String keys : new String[] { null, "", "   " }) {
			for (String active : new String[] { null, "", "  " }) {
				Keyring keyring = KeyringFactory.create(K0, keys, active);
				assertThat(keyring.ids()).containsExactly("k0");
				assertThat(keyring.activeId()).isEqualTo("k0");
			}
		}
	}

	@Test
	void extraKeysAreAddedInOrderAndTheActiveOneIsSelected() {
		Keyring keyring = KeyringFactory.create(K0, "k1:" + K1 + ",k2:" + K2, "k1");

		assertThat(keyring.ids()).containsExactly("k0", "k1", "k2");
		assertThat(keyring.activeId()).isEqualTo("k1");
	}

	@Test
	void whitespaceAroundEntriesIdsAndValuesIsTrimmed() {
		Keyring keyring = KeyringFactory.create(" " + K0 + " ", "  k1 : " + K1 + " , k2:" + K2 + "  ", " k2 ");

		assertThat(keyring.ids()).containsExactly("k0", "k1", "k2");
		assertThat(keyring.activeId()).isEqualTo("k2");
	}

	@Test
	void theIdListIsImmutable() {
		Keyring keyring = KeyringFactory.create(K0, "k1:" + K1, "k0");

		assertThatThrownBy(() -> keyring.ids().add("k9")).isInstanceOf(UnsupportedOperationException.class);
		assertThat(keyring.ids()).isEqualTo(List.of("k0", "k1"));
	}

	@Test
	void theGatewayKeyKeepsTodaysFixedMessageForEveryInvalidValue() {
		String shortKey = Base64.getEncoder().encodeToString("too-short".getBytes());
		for (String bad : new String[] { "%%%not-base64%%%", shortKey, "   ", null, "" }) {
			rejects(bad, "", "k0", LEGACY_INVALID, bad == null || bad.isBlank() ? "zz-never" : bad);
		}
		rejects("%%%SENTINELBAD%%%", "k1:" + K1, "k1", LEGACY_INVALID, "SENTINELBAD", K1);
	}

	@Test
	void aBlankGatewayKeyIsAcceptedOnlyWhenExtraKeysTakeItsPlaceAndAnotherKeyIsActive() {
		Keyring keyring = KeyringFactory.create("", "k1:" + K1, "k1");

		assertThat(keyring.ids()).containsExactly("k1");
		assertThat(keyring.activeId()).isEqualTo("k1");
		// Default active id k0 does not exist then: fixed active-key message, not a silent fallback.
		rejects("", "k1:" + K1, "k0", ACTIVE_MISSING, K1);
		rejects(null, "k1:" + K1, null, ACTIVE_MISSING, K1);
	}

	@Test
	void malformedBase64InAnExtraKeyIsRejectedWithoutEchoingIt() {
		rejects(K0, "k1:%%SENTINELBAD%%", "k0", KEY_INVALID, "SENTINELBAD");
		rejects(K0, "k1:ab cd", "k0", KEY_INVALID, "ab cd");
		rejects(K0, "k1:", "k0", KEY_INVALID);
	}

	@Test
	void aKeyThatIsNotExactly32BytesIsRejectedWithoutEchoingIt() {
		for (int len : new int[] { 0, 1, 16, 24, 31, 33, 64 }) {
			String wrong = Base64.getEncoder().encodeToString(new byte[len]).replace('A', 'Q');
			rejects(K0, "k1:" + wrong, "k0", len == 0 ? KEY_INVALID : KEY_INVALID, wrong.isEmpty() ? "zz-never" : wrong);
		}
	}

	@Test
	void duplicateIdsAreRejected() {
		rejects(K0, "k1:" + K1 + ",k1:" + K2, "k0", ID_DUPLICATE, K1, K2);
	}

	@Test
	void k0InTheKeysListIsReservedForTheGatewayCredentialsKey() {
		rejects(K0, "k0:" + K1, "k0", ID_RESERVED, K1);
		rejects("", "k0:" + K1, "k0", ID_RESERVED, K1);
	}

	@Test
	void idsMustMatchTheDocumentedPattern() {
		for (String id : new String[] { "K1", "k-1", "k_1", "abcdefghi", "k 1", "k.1", "", "legacy", "unknown" }) {
			rejects(K0, id + ":" + K1, "k0", ID_INVALID, K1);
		}
	}

	@Test
	void theActiveIdMustExistAndMatchThePattern() {
		rejects(K0, "k1:" + K1, "k9", ACTIVE_MISSING, K1);
		rejects(K0, "", "k1", ACTIVE_MISSING);
		rejects(K0, "k1:" + K1, "K1", ACTIVE_MISSING, K1);
		rejects(K0, "k1:" + K1, "k1.", ACTIVE_MISSING, K1);
	}

	@Test
	void emptyEntriesAndEntriesWithoutAColonAreRejected() {
		for (String keys : new String[] { "k1:" + K1 + ",", ",k1:" + K1, "k1:" + K1 + ",,k2:" + K2,
				"k1:" + K1 + ", ,k2:" + K2, "," , "k1" + K1, K1 }) {
			rejects(K0, keys, "k0", KEYS_MALFORMED, K1, K2);
		}
	}

	@Test
	void aColonInsideTheBase64PartIsNotAllowedAndTheSplitIsOnTheFirstColon() {
		rejects(K0, "k1:" + K1 + ":" + K2, "k0", KEY_INVALID, K1, K2);
	}

	@Test
	void toStringNeverExposesKeyMaterialButMayListIds() {
		Keyring keyring = KeyringFactory.create(K0, "k1:" + K1, "k1");

		assertThat(keyring.toString()).doesNotContain(K0).doesNotContain(K1)
				.doesNotContain(new String(Base64.getDecoder().decode(K0))).contains("k1");
	}
}
