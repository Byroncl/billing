package com.kodicia.billing.apikeys.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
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
	void toStringNeverPrintsSecretOrHash() {
		ApiKeySecrets.GeneratedSecret g = secrets.generate();

		assertThat(g.toString()).doesNotContain(g.secret()).doesNotContain(g.hash());
	}
}
