package com.kodicia.billing.crypto;

import static com.kodicia.billing.crypto.KeyringFactoryTest.K0;
import static com.kodicia.billing.crypto.KeyringFactoryTest.K1;
import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The property wiring of the keyring ({@code gateway.credentials.key}, {@code kodicia.crypto.keys},
 * {@code kodicia.crypto.active-key-id}) through a plain ApplicationContextRunner: no Spring Boot test context is added.
 */
class KeyringContextTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(CredentialsCipher.class);

	private static Throwable root(Throwable t) {
		Throwable cause = t;
		while (cause.getCause() != null) {
			cause = cause.getCause();
		}
		return cause;
	}

	@Test
	void todaysConfigurationWithOnlyTheGatewayKeyStartsAndWritesK0() {
		runner.withPropertyValues("gateway.credentials.key=" + K0).run(ctx -> {
			assertThat(ctx).hasNotFailed();
			CredentialsCipher cipher = ctx.getBean(CredentialsCipher.class);
			assertThat(cipher.activeKeyId()).isEqualTo("k0");
			assertThat(cipher.keyIds()).containsExactly("k0");
			assertThat(cipher.encrypt("x")).startsWith("k0.");
		});
	}

	@Test
	void anEmptyActiveIdFromAnUnsetEnvironmentVariableMeansK0() {
		runner.withPropertyValues("gateway.credentials.key=" + K0, "kodicia.crypto.keys=",
				"kodicia.crypto.active-key-id=").run(ctx -> {
					assertThat(ctx).hasNotFailed();
					assertThat(ctx.getBean(CredentialsCipher.class).activeKeyId()).isEqualTo("k0");
				});
	}

	@Test
	void extraKeysAndTheActiveKeyAreReadFromTheDocumentedProperties() {
		runner.withPropertyValues("gateway.credentials.key=" + K0, "kodicia.crypto.keys=k1:" + K1,
				"kodicia.crypto.active-key-id=k1").run(ctx -> {
					assertThat(ctx).hasNotFailed();
					CredentialsCipher cipher = ctx.getBean(CredentialsCipher.class);
					assertThat(cipher.keyIds()).containsExactly("k0", "k1");
					assertThat(cipher.encrypt("x")).startsWith("k1.");
				});
	}

	@Test
	void aMissingOrInvalidGatewayKeyStillFailsStartupWithTodaysMessage() {
		for (String bad : new String[] { "", "%%%SENTINELBAD%%%" }) {
			runner.withPropertyValues("gateway.credentials.key=" + bad).run(ctx -> {
				assertThat(ctx).hasFailed();
				assertThat(root(ctx.getStartupFailure())).isInstanceOf(IllegalStateException.class)
						.hasMessage("GATEWAY_CREDENTIALS_KEY must be a base64-encoded 32-byte key");
			});
		}
		runner.run(ctx -> assertThat(root(ctx.getStartupFailure()))
				.hasMessage("GATEWAY_CREDENTIALS_KEY must be a base64-encoded 32-byte key"));
	}

	@Test
	void everyNewValidationFailureStopsStartupWithAFixedMessageThatNeverEchoesTheValue() {
		String[][] cases = {
				{ "kodicia.crypto.keys=k1:%%SENTINELBAD%%", "k0", KeyringFactoryTest.KEY_INVALID },
				{ "kodicia.crypto.keys=k0:" + K1, "k0", KeyringFactoryTest.ID_RESERVED },
				{ "kodicia.crypto.keys=k1:" + K1 + ",k1:" + K1, "k0", KeyringFactoryTest.ID_DUPLICATE },
				{ "kodicia.crypto.keys=BAD_ID:" + K1, "k0", KeyringFactoryTest.ID_INVALID },
				{ "kodicia.crypto.keys=k1:" + K1, "k9", KeyringFactoryTest.ACTIVE_MISSING },
				{ "kodicia.crypto.keys=k1:" + K1 + ",", "k0", KeyringFactoryTest.KEYS_MALFORMED } };
		for (String[] c : cases) {
			runner.withPropertyValues("gateway.credentials.key=" + K0, c[0], "kodicia.crypto.active-key-id=" + c[1])
					.run(ctx -> {
						assertThat(ctx).hasFailed();
						Throwable root = root(ctx.getStartupFailure());
						assertThat(root).isInstanceOf(InvalidKeyringException.class).hasMessage(c[2]);
						assertThat(root.toString()).doesNotContain(K0).doesNotContain(K1).doesNotContain("SENTINELBAD");
					});
		}
	}
}
