package com.kodicia.billing.gateways.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.dto.GatewayResponse;
import com.kodicia.billing.gateways.dto.TenantGatewayResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The tenant can only restrict: the effective set is the gateway's document minus the tenant's disabled names. */
class TenantGatewayCapabilitiesTest {

	private static final GatewayCapabilities DOC = GatewayCapabilities.builder().currencies("USD")
			.support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", 25)).support(Capability.BANK_CATALOG)
			.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 30)).build();

	private static TenantGateway entry(GatewayCapabilities doc) {
		Gateway g = Gateway.create("BANKY", "Banky", null);
		if (doc != null) {
			g.replaceCapabilities(doc, Instant.parse("2026-01-01T00:00:00Z"));
		}
		return TenantGateway.create(7L, g, "ENC");
	}

	@Test
	void withNothingDisabledTheEffectiveSetIsTheWholeDocument() {
		TenantGateway tg = entry(DOC);

		assertThat(tg.disabledCapabilities()).isEmpty();
		assertThat(tg.effectiveCapabilities()).contains(DOC);
	}

	@Test
	void disabledCapabilitiesAreSubtracted() {
		TenantGateway tg = entry(DOC);
		tg.replaceDisabledCapabilities(Set.of(Capability.BANK_CATALOG));

		GatewayCapabilities effective = tg.effectiveCapabilities().orElseThrow();
		assertThat(effective.supported().keySet()).containsExactly(Capability.LINK_PAYMENT, Capability.STATUS_QUERY);
		assertThat(effective.intParameter(Capability.LINK_PAYMENT, "linksPerMinute")).hasValue(25);
		assertThat(effective.currencies()).containsExactly("USD");
	}

	@Test
	void aTenantCanNeverAddACapabilityAndUnknownRestrictionsChangeNothing() {
		TenantGateway tg = entry(DOC);
		tg.replaceDisabledCapabilities(Set.of(Capability.REVERSAL));

		assertThat(tg.effectiveCapabilities()).contains(DOC);
		assertThat(tg.effectiveCapabilities().orElseThrow().supports(Capability.REVERSAL)).isFalse();
	}

	@Test
	void aGatewayWithoutADocumentHasNoEffectiveCapabilities() {
		TenantGateway tg = entry(null);
		tg.replaceDisabledCapabilities(Set.of(Capability.LINK_PAYMENT));

		assertThat(tg.effectiveCapabilities()).isEmpty();
	}

	@Test
	void replacingTheRestrictionsIsIdempotentTouchesOnlyOnRealChangeAndSortsByVocabulary() {
		TenantGateway tg = entry(DOC);
		Instant created = tg.getUpdatedAt();

		tg.replaceDisabledCapabilities(Set.of(Capability.STATUS_QUERY, Capability.LINK_PAYMENT));
		assertThat(tg.disabledCapabilities()).containsExactly(Capability.LINK_PAYMENT, Capability.STATUS_QUERY);
		assertThat(tg.getUpdatedAt()).isAfterOrEqualTo(created);

		Instant afterFirst = tg.getUpdatedAt();
		assertThat(tg.replaceDisabledCapabilities(Set.of(Capability.LINK_PAYMENT, Capability.STATUS_QUERY))).isFalse();
		assertThat(tg.getUpdatedAt()).isEqualTo(afterFirst);
		assertThat(tg.replaceDisabledCapabilities(Set.of())).isTrue();
		assertThat(tg.disabledCapabilities()).isEmpty();
	}

	@Test
	void theResponsesShowTheRestrictionsAndTheEffectiveDocumentInTheCatalogShape() {
		TenantGateway tg = entry(DOC);
		tg.replaceDisabledCapabilities(Set.of(Capability.BANK_CATALOG));
		java.util.UUID tenant = java.util.UUID.randomUUID();

		TenantGatewayResponse response = TenantGatewayResponse.from(tenant, tg);
		GatewayResponse catalog = GatewayResponse.from(tg.getGateway());

		assertThat(response.disabledCapabilities()).containsExactly("BANK_CATALOG");
		assertThat(response.effectiveCapabilities().supported()).containsOnlyKeys("LINK_PAYMENT", "STATUS_QUERY");
		assertThat(catalog.capabilities().supported()).containsOnlyKeys("LINK_PAYMENT", "BANK_CATALOG",
				"STATUS_QUERY");
		assertThat(catalog.capabilitiesSyncedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
		assertThat(catalog.capabilities().currencies()).isEqualTo(List.of("USD"));
		assertThat(response.effectiveCapabilities().version()).isEqualTo(1);
	}

	@Test
	void aGatewayWithoutADocumentShowsNullAndAnEmptyRestrictionList() {
		TenantGateway tg = entry(null);

		TenantGatewayResponse response = TenantGatewayResponse.from(java.util.UUID.randomUUID(), tg);

		assertThat(response.effectiveCapabilities()).isNull();
		assertThat(response.disabledCapabilities()).isEmpty();
		assertThat(GatewayResponse.from(tg.getGateway()).capabilities()).isNull();
		assertThat(GatewayResponse.from(tg.getGateway()).capabilitiesSyncedAt()).isNull();
	}
}
