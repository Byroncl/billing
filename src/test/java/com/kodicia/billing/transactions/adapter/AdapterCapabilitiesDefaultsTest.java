package com.kodicia.billing.transactions.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What an adapter that declares nothing gets, and how {@code rateLimits()} follows the capability document. */
class AdapterCapabilitiesDefaultsTest {

	private static class Plain implements PaymentGatewayAdapter {

		@Override
		public String code() {
			return "PLAIN";
		}

		@Override
		public ChargeResult charge(ChargeRequest request) {
			throw new UnsupportedOperationException();
		}
	}

	@Test
	void aServerChargeAdapterWithoutStatusLookupDefaultsToDirectChargeInUsd() {
		GatewayCapabilities caps = new Plain().capabilities();

		assertThat(caps.version()).isEqualTo(1);
		assertThat(caps.supported().keySet()).containsExactly(Capability.DIRECT_CHARGE);
		assertThat(caps.currencies()).containsExactly("USD");
		assertThat(caps.minAmount()).isNull();
		assertThat(caps.maxAmount()).isNull();
	}

	@Test
	void aLinkAdapterDefaultsToLinkPayment() {
		PaymentGatewayAdapter link = new Plain() {
			@Override
			public GatewayFlow flow() {
				return GatewayFlow.LINK;
			}
		};

		assertThat(link.capabilities().supported().keySet()).containsExactly(Capability.LINK_PAYMENT);
	}

	@Test
	void implementingQueryStatusAddsStatusQuery() {
		PaymentGatewayAdapter withLookup = new Plain() {
			@Override
			public Optional<ChargeResult> queryStatus(ChargeQuery query) {
				return Optional.empty();
			}
		};

		assertThat(withLookup.capabilities().supported().keySet()).containsExactly(Capability.DIRECT_CHARGE,
				Capability.STATUS_QUERY);
		assertThat(new Plain().capabilities().supports(Capability.STATUS_QUERY)).isFalse();
	}

	@Test
	void theDefaultRateLimitsAreDerivedAndStayUnlimited() {
		assertThat(new Plain().rateLimits()).isEqualTo(GatewayRateLimits.UNLIMITED);
	}

	@Test
	void rateLimitsAreDerivedFromTheDeclaredCapabilities() {
		PaymentGatewayAdapter declared = new Plain() {
			@Override
			public GatewayCapabilities capabilities() {
				return GatewayCapabilities.builder().currencies("USD")
						.support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", 5))
						.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 9)).build();
			}
		};

		assertThat(declared.rateLimits()).isEqualTo(new GatewayRateLimits(5, 9, Duration.ofSeconds(3)));
	}

	@Test
	void fromTakesTheOnDemandIntervalFromTheCaller() {
		GatewayCapabilities caps = GatewayCapabilities.builder().currencies("USD")
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 12)).build();

		assertThat(GatewayRateLimits.from(caps, Duration.ofSeconds(8)))
				.isEqualTo(new GatewayRateLimits(0, 12, Duration.ofSeconds(8)));
		assertThat(GatewayRateLimits.from(caps, null).onDemandCheckInterval())
				.isEqualTo(GatewayRateLimits.DEFAULT_ON_DEMAND_INTERVAL);
	}

	@Test
	void theRegistryListsItsAdapters() {
		PaymentGatewayAdapter one = new Plain();
		assertThat(new PaymentGatewayRegistry(java.util.List.of(one)).adapters()).containsExactly(one);
	}
}
