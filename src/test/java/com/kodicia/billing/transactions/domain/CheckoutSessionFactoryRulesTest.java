package com.kodicia.billing.transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A checkout session can never be created without the API key that creates it: the widget would reject it. */
class CheckoutSessionFactoryRulesTest {

	private static CheckoutSession create(Long apiKeyId) {
		Instant now = Instant.now();
		return CheckoutSession.create(1L, apiKeyId, 2L, "order-1", new BigDecimal("5.00"), null, null, "h".repeat(64),
				now.plusSeconds(60), now);
	}

	@Test
	void nullApiKeyIdIsRejectedExplicitly() {
		assertThatThrownBy(() -> create(null)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("apiKeyId");
	}

	@Test
	void aRealApiKeyIdIsStored() {
		assertThat(create(9L).getApiKeyId()).isEqualTo(9L);
	}

	@Test
	void everyPublicStaticCreateOverloadRequiresAnApiKeyId() {
		List<Method> creates = Arrays.stream(CheckoutSession.class.getDeclaredMethods())
				.filter(m -> m.getName().equals("create") && Modifier.isPublic(m.getModifiers())
						&& Modifier.isStatic(m.getModifiers()))
				.toList();

		assertThat(creates).isNotEmpty();
		assertThat(creates).allSatisfy(m -> assertThat(m.getParameters())
				.as("overload %s must carry the api key id", m)
				.anyMatch(p -> p.getName().equals("apiKeyId")));
	}
}
