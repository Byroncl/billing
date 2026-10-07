package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.ChargeResult.Outcome;
import org.junit.jupiter.api.Test;

/** The outcome the adapter port returns is generic: it knows CANCELED and an optional short provider status. */
class ChargeResultTest {

	@Test
	void theOutcomesAreTheGenericFour() {
		assertThat(Outcome.values()).containsExactly(Outcome.APPROVED, Outcome.DECLINED, Outcome.CANCELED,
				Outcome.FAILED);
	}

	@Test
	void factoriesBuildEachOutcomeWithoutAProviderStatusByDefault() {
		assertThat(ChargeResult.approved("r").outcome()).isEqualTo(Outcome.APPROVED);
		assertThat(ChargeResult.declined("r").outcome()).isEqualTo(Outcome.DECLINED);
		assertThat(ChargeResult.canceled("r").outcome()).isEqualTo(Outcome.CANCELED);
		assertThat(ChargeResult.failed("r").outcome()).isEqualTo(Outcome.FAILED);
		assertThat(ChargeResult.canceled("r").gatewayReference()).isEqualTo("r");
		assertThat(ChargeResult.approved("r").providerStatus()).isNull();
		assertThat(new ChargeResult(Outcome.APPROVED, "r").providerStatus()).isNull();
	}

	@Test
	void theProviderStatusIsCarriedWhenTheAdapterGivesOne() {
		assertThat(ChargeResult.approved("r", "3").providerStatus()).isEqualTo("3");
		assertThat(ChargeResult.declined("r", "7").providerStatus()).isEqualTo("7");
		assertThat(ChargeResult.canceled("r", "2").providerStatus()).isEqualTo("2");
		assertThat(ChargeResult.failed("r", "9").providerStatus()).isEqualTo("9");
		assertThat(ChargeResult.approved("r", "3")).isNotEqualTo(ChargeResult.approved("r"));
	}
}
