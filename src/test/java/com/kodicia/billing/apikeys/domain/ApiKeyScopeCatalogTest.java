package com.kodicia.billing.apikeys.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The scope catalog is closed: the eight scopes that existed before T38b keep their wire values; webhooks:write (T38b) and refunds:write and refunds:read (T35a) are new. */
class ApiKeyScopeCatalogTest {

	@Test
	void theCatalogIsTheEightOldScopesInOrderPlusTheNewOnes() {
		assertThat(Arrays.stream(ApiKeyScope.values()).map(ApiKeyScope::value).toList()).containsExactly("users:read",
				"users:write", "gateways:read", "gateways:write", "transactions:create", "transactions:read",
				"configurations:read", "configurations:write", "webhooks:write", "refunds:write", "refunds:read");
	}

	@Test
	void theRefundScopesRoundTripAndTheOldCreateSpellingIsNotACatalogValue() {
		assertThat(ApiKeyScope.fromValue("refunds:write")).isEqualTo(ApiKeyScope.REFUNDS_WRITE);
		assertThat(ApiKeyScope.fromValue("refunds:read")).isEqualTo(ApiKeyScope.REFUNDS_READ);
		for (String bad : List.of("refunds:create", "refunds", "REFUNDS:WRITE", "refunds:read ")) {
			assertThatThrownBy(() -> ApiKeyScope.fromValue(bad)).isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void webhooksWriteRoundTripsAndNearMissesAreRejected() {
		assertThat(ApiKeyScope.fromValue("webhooks:write")).isEqualTo(ApiKeyScope.WEBHOOKS_WRITE);
		for (String bad : List.of("webhooks:read", "webhooks", "WEBHOOKS:WRITE", "webhooks:write ", "")) {
			assertThatThrownBy(() -> ApiKeyScope.fromValue(bad)).isInstanceOf(IllegalArgumentException.class);
		}
	}
}
