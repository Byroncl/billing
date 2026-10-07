package com.kodicia.billing.transactions.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The generic short client reference and the provider-declared defaults of {@link PaymentGatewayAdapter}. */
class ClientReferencesTest {

	@Test
	void generatesExactlyTheRequestedLengthFromTheBase32Alphabet() {
		for (int length : new int[] { 1, 12, 14, 40 }) {
			assertThat(ClientReferences.generate(length)).hasSize(length).matches("[A-Z2-7]{" + length + "}");
		}
	}

	@Test
	void referencesAreRandom() {
		Set<String> refs = new HashSet<>();
		for (int i = 0; i < 200; i++) {
			refs.add(ClientReferences.generate(14));
		}
		assertThat(refs).hasSize(200);
	}

	@Test
	void aCustomAlphabetIsHonoured() {
		assertThat(ClientReferences.generate(30, "ab")).hasSize(30).matches("[ab]{30}");
	}

	@Test
	void aNonPositiveLengthOrEmptyAlphabetIsRejected() {
		assertThatThrownBy(() -> ClientReferences.generate(0)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> ClientReferences.generate(-3)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> ClientReferences.generate(5, "")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void anAdapterThatDeclaresNothingNeedsNoShortReferenceAndIsUnlimited() {
		PaymentGatewayAdapter adapter = new PaymentGatewayAdapter() {
			@Override
			public String code() {
				return "PLAIN";
			}

			@Override
			public ChargeResult charge(ChargeRequest request) {
				throw new UnsupportedOperationException();
			}
		};
		assertThat(adapter.clientReferenceLength()).isZero();
		assertThat(adapter.rateLimits()).isEqualTo(GatewayRateLimits.UNLIMITED);
		assertThat(adapter.rateLimits().linksPerMinute()).isZero();
		assertThat(adapter.rateLimits().statusQueriesPerMinute()).isZero();
		assertThat(adapter.rateLimits().onDemandCheckInterval()).isEqualTo(Duration.ofSeconds(3));
	}

	@Test
	void rateLimitsRejectNegativeValuesAndDefaultTheInterval() {
		assertThatThrownBy(() -> new GatewayRateLimits(-1, 0, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new GatewayRateLimits(0, -1, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new GatewayRateLimits(0, 0, Duration.ofSeconds(-1)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(new GatewayRateLimits(5, 6, null).onDemandCheckInterval()).isEqualTo(Duration.ofSeconds(3));
		assertThat(new GatewayRateLimits(5, 6, Duration.ofSeconds(9)).onDemandCheckInterval())
				.isEqualTo(Duration.ofSeconds(9));
	}
}
