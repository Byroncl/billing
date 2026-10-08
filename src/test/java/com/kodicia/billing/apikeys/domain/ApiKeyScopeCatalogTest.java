package com.kodicia.billing.apikeys.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The scope catalog is closed: the eight scopes that existed before T38b keep their wire values, and one is new. */
class ApiKeyScopeCatalogTest {

	@Test
	void theCatalogIsTheEightOldScopesInOrderPlusWebhooksWrite() {
		assertThat(Arrays.stream(ApiKeyScope.values()).map(ApiKeyScope::value).toList()).containsExactly("users:read",
				"users:write", "gateways:read", "gateways:write", "transactions:create", "transactions:read",
				"configurations:read", "configurations:write", "webhooks:write");
	}

	@Test
	void webhooksWriteRoundTripsAndNearMissesAreRejected() {
		assertThat(ApiKeyScope.fromValue("webhooks:write")).isEqualTo(ApiKeyScope.WEBHOOKS_WRITE);
		for (String bad : List.of("webhooks:read", "webhooks", "WEBHOOKS:WRITE", "webhooks:write ", "")) {
			assertThatThrownBy(() -> ApiKeyScope.fromValue(bad)).isInstanceOf(IllegalArgumentException.class);
		}
	}
}
