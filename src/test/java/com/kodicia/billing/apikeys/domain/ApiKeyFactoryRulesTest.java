package com.kodicia.billing.apikeys.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A new API key can never be created without a public key: it would never pass the widget. */
class ApiKeyFactoryRulesTest {

	private static ApiKey create(String publicKey) {
		return ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ), (Instant) null, "kod_abcdefgh", "HASH", Set.of(),
				publicKey);
	}

	@Test
	void nullPublicKeyIsRejectedExplicitly() {
		assertThatThrownBy(() -> create(null)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("public key");
	}

	@Test
	void blankPublicKeyIsRejectedExplicitly() {
		assertThatThrownBy(() -> create("")).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("public key");
		assertThatThrownBy(() -> create("   ")).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("public key");
	}

	@Test
	void aRealPublicKeyIsStored() {
		assertThat(create("kod_pk_ABCDEFGHIJKLMNOPQRSTUV01").getPublicKey()).isEqualTo("kod_pk_ABCDEFGHIJKLMNOPQRSTUV01");
	}

	@Test
	void everyPublicStaticCreateOverloadRequiresAPublicKey() {
		List<Method> creates = Arrays.stream(ApiKey.class.getDeclaredMethods())
				.filter(m -> m.getName().equals("create") && Modifier.isPublic(m.getModifiers())
						&& Modifier.isStatic(m.getModifiers()))
				.toList();

		assertThat(creates).isNotEmpty();
		assertThat(creates).allSatisfy(m -> assertThat(m.getParameters())
				.as("overload %s must carry the public key", m)
				.anyMatch(p -> p.getName().equals("publicKey")));
	}
}
