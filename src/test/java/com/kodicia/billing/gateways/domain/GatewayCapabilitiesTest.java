package com.kodicia.billing.gateways.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The capability vocabulary and its document: validation, immutability, semantic equality and the stable JSON. */
class GatewayCapabilitiesTest {

	private static GatewayCapabilities.Builder base() {
		return GatewayCapabilities.builder().currencies("USD");
	}

	// ---- vocabulary ----

	@Test
	void theVocabularyIsClosedAndOrdered() {
		assertThat(Capability.values()).extracting(Enum::name).containsExactly("LINK_PAYMENT", "DIRECT_CHARGE",
				"STATUS_QUERY", "EXTERNAL_NOTIFICATION", "BANK_CATALOG", "REVERSAL", "PARTIAL_REFUND", "TOKENIZATION",
				"INSTALLMENTS");
	}

	// ---- construction ----

	@Test
	void aDocumentStartsAtVersionOneAndExposesWhatItSupports() {
		GatewayCapabilities caps = base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 30))
				.support(Capability.BANK_CATALOG).minAmount(new BigDecimal("0.01")).build();

		assertThat(caps.version()).isEqualTo(1);
		assertThat(caps.supports(Capability.STATUS_QUERY)).isTrue();
		assertThat(caps.supports(Capability.BANK_CATALOG)).isTrue();
		assertThat(caps.supports(Capability.REVERSAL)).isFalse();
		assertThat(caps.intParameter(Capability.STATUS_QUERY, "maxPerMinute")).hasValue(30);
		assertThat(caps.intParameter(Capability.STATUS_QUERY, "other")).isEmpty();
		assertThat(caps.intParameter(Capability.REVERSAL, "maxPerMinute")).isEmpty();
		assertThat(caps.parameters(Capability.BANK_CATALOG)).isEmpty();
		assertThat(caps.currencies()).containsExactly("USD");
		assertThat(caps.minAmount()).isEqualByComparingTo("0.01");
		assertThat(caps.maxAmount()).isNull();
	}

	@Test
	void theDocumentIsImmutableAndCopiesItsInput() {
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("maxPerMinute", 10);
		Map<Capability, Map<String, Object>> supported = new LinkedHashMap<>();
		supported.put(Capability.STATUS_QUERY, params);
		Set<String> currencies = new java.util.HashSet<>(Set.of("USD"));
		GatewayCapabilities caps = new GatewayCapabilities(1, supported, currencies, null, null);

		params.put("maxPerMinute", 99);
		supported.put(Capability.REVERSAL, Map.of());
		currencies.add("EUR");

		assertThat(caps.intParameter(Capability.STATUS_QUERY, "maxPerMinute")).hasValue(10);
		assertThat(caps.supports(Capability.REVERSAL)).isFalse();
		assertThat(caps.currencies()).containsExactly("USD");
		assertThatThrownBy(() -> caps.supported().put(Capability.REVERSAL, Map.of()))
				.isInstanceOf(UnsupportedOperationException.class);
		assertThatThrownBy(() -> caps.parameters(Capability.STATUS_QUERY).put("x", 1))
				.isInstanceOf(UnsupportedOperationException.class);
		assertThatThrownBy(() -> caps.currencies().add("EUR")).isInstanceOf(UnsupportedOperationException.class);
	}

	// ---- validation per capability convention ----

	@Test
	void parametersFollowTheConventionOfEachCapability() {
		List<GatewayCapabilities.Builder> invalid = new ArrayList<>();
		invalid.add(base().support(Capability.STATUS_QUERY, Map.of("perMinute", 5)));
		invalid.add(base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", -1)));
		invalid.add(base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", "many")));
		invalid.add(base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 1.5)));
		invalid.add(base().support(Capability.LINK_PAYMENT, Map.of("ttlHoursMin", 0)));
		invalid.add(base().support(Capability.LINK_PAYMENT, Map.of("ttlHoursMin", 5, "ttlHoursMax", 2)));
		invalid.add(base().support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", -3)));
		invalid.add(base().support(Capability.REVERSAL, Map.of("partial", "yes")));
		invalid.add(base().support(Capability.REVERSAL, Map.of("cutoffLocalTime", "25:99", "zone", "UTC")));
		invalid.add(base().support(Capability.REVERSAL, Map.of("cutoffLocalTime", "20:00")));
		invalid.add(base().support(Capability.REVERSAL, Map.of("zone", "Not/AZone")));
		invalid.add(base().support(Capability.REVERSAL, Map.of("sameDayOnly", 1)));
		invalid.add(base().support(Capability.BANK_CATALOG, Map.of("banks", 3)));
		invalid.add(base().support(Capability.PARTIAL_REFUND, Map.of("x", 1)));
		invalid.add(base().support(Capability.DIRECT_CHARGE, Map.of("x", 1)));
		invalid.add(base().support(Capability.TOKENIZATION, Map.of("x", 1)));
		invalid.add(base().support(Capability.INSTALLMENTS, Map.of("x", 1)));
		invalid.add(base().support(Capability.EXTERNAL_NOTIFICATION, Map.of("x", 1)));
		invalid.add(base().support(Capability.STATUS_QUERY, Map.of("nested", Map.of("a", 1))));
		for (GatewayCapabilities.Builder builder : invalid) {
			assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void conventionalParametersAreAccepted() {
		GatewayCapabilities caps = base().support(Capability.LINK_PAYMENT,
				Map.of("linksPerMinute", 0, "ttlHoursMin", 1, "ttlHoursMax", 24))
				.support(Capability.REVERSAL, Map.of("partial", false, "sameDayOnly", true, "cutoffLocalTime", "20:00",
						"zone", "America/Guayaquil"))
				.build();

		assertThat(caps.parameters(Capability.REVERSAL)).containsEntry("cutoffLocalTime", "20:00")
				.containsEntry("zone", "America/Guayaquil").containsEntry("partial", false);
	}

	@Test
	void currenciesAndAmountRangeAreValidated() {
		assertThatThrownBy(() -> GatewayCapabilities.builder().build()).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GatewayCapabilities.builder().currencies("usd").build())
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GatewayCapabilities.builder().currencies("USDX").build())
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> base().minAmount(new BigDecimal("-1")).build())
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> base().maxAmount(BigDecimal.ZERO).build()).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> base().minAmount(new BigDecimal("10")).maxAmount(new BigDecimal("5")).build())
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new GatewayCapabilities(2, Map.of(), Set.of("USD"), null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(base().minAmount(new BigDecimal("5")).maxAmount(new BigDecimal("5")).build().maxAmount())
				.isEqualByComparingTo("5");
	}

	// ---- semantic equality ----

	@Test
	void numberTypesAndOrderDoNotMakeTwoDocumentsDiffer() {
		Map<String, Object> asInt = new LinkedHashMap<>();
		asInt.put("linksPerMinute", 25);
		asInt.put("ttlHoursMin", 1);
		asInt.put("ttlHoursMax", 24);
		Map<String, Object> mixed = new LinkedHashMap<>();
		mixed.put("ttlHoursMax", 24.0);
		mixed.put("ttlHoursMin", new BigDecimal("1.00"));
		mixed.put("linksPerMinute", 25L);

		GatewayCapabilities a = base().support(Capability.LINK_PAYMENT, asInt)
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 5)).minAmount(new BigDecimal("0.01"))
				.maxAmount(new BigDecimal("100")).build();
		GatewayCapabilities b = GatewayCapabilities.builder().currencies("USD")
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", new BigDecimal("5.0")))
				.support(Capability.LINK_PAYMENT, mixed).minAmount(new BigDecimal("0.010"))
				.maxAmount(new BigDecimal("100.00")).build();

		assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
		assertThat(a.toJson()).isEqualTo(b.toJson());
	}

	@Test
	void aRealDifferenceIsStillADifference() {
		GatewayCapabilities a = base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 5)).build();

		assertThat(a).isNotEqualTo(base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 6)).build());
		assertThat(a).isNotEqualTo(base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 5))
				.support(Capability.BANK_CATALOG).build());
		assertThat(a).isNotEqualTo(GatewayCapabilities.builder().currencies("USD", "EUR")
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 5)).build());
		assertThat(a).isNotEqualTo(base().support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 5))
				.maxAmount(new BigDecimal("9")).build());
	}

	// ---- the stored document ----

	@Test
	void theDocumentRoundTripsThroughItsMapFormEvenWhenNumbersComeBackAsDoubles() {
		GatewayCapabilities original = base().support(Capability.LINK_PAYMENT,
				Map.of("linksPerMinute", 25, "ttlHoursMin", 1, "ttlHoursMax", 24))
				.support(Capability.BANK_CATALOG).minAmount(new BigDecimal("0.01")).build();

		Map<String, Object> document = original.toDocument();
		assertThat(document.keySet()).containsExactly("version", "supported", "currencies", "minAmount", "maxAmount");
		assertThat(GatewayCapabilities.fromDocument(document)).isEqualTo(original);

		// What a JSON column hands back: Integer/Double numbers, maps in another order.
		Map<String, Object> reread = new LinkedHashMap<>();
		reread.put("maxAmount", null);
		reread.put("minAmount", 0.01d);
		reread.put("currencies", List.of("USD"));
		Map<String, Object> link = new LinkedHashMap<>();
		link.put("ttlHoursMax", 24.0d);
		link.put("linksPerMinute", 25);
		link.put("ttlHoursMin", 1);
		Map<String, Object> supported = new LinkedHashMap<>();
		supported.put("BANK_CATALOG", Map.of());
		supported.put("LINK_PAYMENT", link);
		reread.put("supported", supported);
		reread.put("version", 1);

		assertThat(GatewayCapabilities.fromDocument(reread)).isEqualTo(original);
	}

	@Test
	void aMalformedOrFutureDocumentIsRefused() {
		Map<String, Object> unknownCapability = Map.of("version", 1, "supported", Map.of("TELEPORT", Map.of()),
				"currencies", List.of("USD"));
		Map<String, Object> future = Map.of("version", 7, "supported", Map.of(), "currencies", List.of("USD"));
		Map<String, Object> noVersion = Map.of("supported", Map.of(), "currencies", List.of("USD"));

		assertThatThrownBy(() -> GatewayCapabilities.fromDocument(unknownCapability))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GatewayCapabilities.fromDocument(future)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GatewayCapabilities.fromDocument(noVersion))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> GatewayCapabilities.fromDocument(null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theJsonIsVersionedSortedAndStable() {
		GatewayCapabilities caps = GatewayCapabilities.builder().currencies("USD", "EUR")
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 30))
				.support(Capability.LINK_PAYMENT, Map.of("ttlHoursMax", 24, "linksPerMinute", 25, "ttlHoursMin", 1))
				.minAmount(new BigDecimal("0.01")).build();

		assertThat(caps.toJson()).isEqualTo("{\"version\":1,\"supported\":{\"LINK_PAYMENT\":{\"linksPerMinute\":25,"
				+ "\"ttlHoursMax\":24,\"ttlHoursMin\":1},\"STATUS_QUERY\":{\"maxPerMinute\":30}},"
				+ "\"currencies\":[\"EUR\",\"USD\"],\"minAmount\":0.01,\"maxAmount\":null}");
	}

	// ---- restriction ----

	@Test
	void withoutRemovesCapabilitiesAndLeavesTheOriginalAlone() {
		GatewayCapabilities caps = base().support(Capability.LINK_PAYMENT).support(Capability.BANK_CATALOG)
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 3)).build();

		GatewayCapabilities restricted = caps.without(Set.of(Capability.BANK_CATALOG, Capability.REVERSAL));

		assertThat(restricted.supported().keySet()).containsExactly(Capability.LINK_PAYMENT, Capability.STATUS_QUERY);
		assertThat(restricted.intParameter(Capability.STATUS_QUERY, "maxPerMinute")).hasValue(3);
		assertThat(restricted.currencies()).isEqualTo(caps.currencies());
		assertThat(caps.supports(Capability.BANK_CATALOG)).isTrue();
		assertThat(caps.without(Set.of())).isEqualTo(caps);
	}
}
