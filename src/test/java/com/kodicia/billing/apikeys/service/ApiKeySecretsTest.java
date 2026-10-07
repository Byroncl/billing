package com.kodicia.billing.apikeys.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ApiKeySecretsTest {

	final ApiKeySecrets secrets = new ApiKeySecrets();

	@Test
	void generatesUrlSafeHighEntropySecretWithPrefixAndSha256Hash() {
		ApiKeySecrets.GeneratedSecret g = secrets.generate();

		assertThat(g.secret()).startsWith("kod_").matches("[A-Za-z0-9_\\-]+");
		assertThat(g.secret().length()).isGreaterThanOrEqualTo(4 + 43);
		assertThat(g.prefix()).hasSize(12).isEqualTo(g.secret().substring(0, 12));
		assertThat(g.hash()).hasSize(64).matches("[0-9a-f]{64}");
		assertThat(g.hash()).isEqualTo(ApiKeySecrets.hash(g.secret()));
	}

	@Test
	void hashIsKnownSha256Hex() {
		assertThat(ApiKeySecrets.hash("abc"))
				.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	@Test
	void secretsAreUnique() {
		Set<String> seen = new HashSet<>();
		for (int i = 0; i < 200; i++) {
			assertThat(seen.add(secrets.generate().secret())).isTrue();
		}
	}

	@Test
	void publicKeyIsKodPkPlus24Base64UrlCharacters() {
		String pk = secrets.generatePublicKey();

		assertThat(pk).matches("kod_pk_[A-Za-z0-9_-]{24}").hasSize(31);
		// Never confusable with a secret key: a secret starts with "kod_" followed by 43 characters.
		assertThat(pk).isNotEqualTo(secrets.generate().secret()).hasSizeLessThan(32);
	}

	@Test
	void publicKeysAreUniqueAndCarryEntropyInEveryPosition() {
		Set<String> seen = new HashSet<>();
		List<Set<Character>> perPosition = new ArrayList<>();
		for (int i = 0; i < 24; i++) {
			perPosition.add(new HashSet<>());
		}
		for (int i = 0; i < 500; i++) {
			String pk = secrets.generatePublicKey();
			assertThat(seen.add(pk)).isTrue();
			String random = pk.substring("kod_pk_".length());
			for (int p = 0; p < random.length(); p++) {
				perPosition.get(p).add(random.charAt(p));
			}
		}
		// 500 draws of 6 random bits per position: a constant or tiny alphabet would mean a broken generator.
		for (Set<Character> chars : perPosition) {
			assertThat(chars.size()).isGreaterThan(20);
		}
	}

	@Test
	void toStringNeverPrintsSecretOrHash() {
		ApiKeySecrets.GeneratedSecret g = secrets.generate();

		assertThat(g.toString()).doesNotContain(g.secret()).doesNotContain(g.hash());
	}
}
