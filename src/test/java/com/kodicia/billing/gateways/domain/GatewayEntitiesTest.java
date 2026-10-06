package com.kodicia.billing.gateways.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class GatewayEntitiesTest {

	@Test
	void gatewayStartsActiveAndNoOpStateCallsDoNotTouchUpdatedAt() {
		Gateway g = Gateway.create("STRIPE", "Stripe", "cards");
		Instant old = Instant.parse("2020-01-01T00:00:00Z");
		ReflectionTestUtils.setField(g, "updatedAt", old);

		assertThat(g.isActive()).isTrue();
		assertThat(g.activate()).isFalse();
		assertThat(g.getUpdatedAt()).isEqualTo(old);
		assertThat(g.deactivate()).isTrue();
		assertThat(g.getUpdatedAt()).isAfter(old);
		ReflectionTestUtils.setField(g, "updatedAt", old);
		assertThat(g.deactivate()).isFalse();
		assertThat(g.getUpdatedAt()).isEqualTo(old);
	}

	@Test
	void gatewayUpdateAppliesOnlyNonNullFieldsAndKeepsCode() {
		Gateway g = Gateway.create("STRIPE", "Stripe", "cards");

		g.update("Stripe Inc", null);

		assertThat(g.getName()).isEqualTo("Stripe Inc");
		assertThat(g.getDescription()).isEqualTo("cards");
		assertThat(g.getCode()).isEqualTo("STRIPE");
	}

	@Test
	void tenantGatewayEnableDisableAreIdempotent() {
		TenantGateway tg = TenantGateway.create(1L, Gateway.create("STRIPE", "Stripe", null), "ENC");
		Instant old = Instant.parse("2020-01-01T00:00:00Z");
		ReflectionTestUtils.setField(tg, "updatedAt", old);

		assertThat(tg.isEnabled()).isTrue();
		assertThat(tg.enable()).isFalse();
		assertThat(tg.getUpdatedAt()).isEqualTo(old);
		assertThat(tg.disable()).isTrue();
		assertThat(tg.getUpdatedAt()).isAfter(old);
		ReflectionTestUtils.setField(tg, "updatedAt", old);
		assertThat(tg.disable()).isFalse();
		assertThat(tg.getUpdatedAt()).isEqualTo(old);
	}

	@Test
	void tenantGatewayToStringNeverPrintsCredentials() {
		TenantGateway tg = TenantGateway.create(1L, Gateway.create("STRIPE", "Stripe", null), "ENCRYPTED-BLOB-XYZ");

		assertThat(tg.toString()).doesNotContain("ENCRYPTED-BLOB-XYZ");
	}
}
