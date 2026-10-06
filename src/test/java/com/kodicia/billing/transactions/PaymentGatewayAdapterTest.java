package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentGatewayAdapterTest {

	private static PaymentGatewayAdapter adapter(String code) {
		return new PaymentGatewayAdapter() {
			@Override
			public String code() {
				return code;
			}

			@Override
			public ChargeResult charge(ChargeRequest request) {
				return ChargeResult.approved("x");
			}
		};
	}

	@Test
	void registryResolvesByCode() {
		PaymentGatewayRegistry registry = new PaymentGatewayRegistry(List.of(adapter("A"), adapter("B")));
		assertThat(registry.find("A")).get().extracting(PaymentGatewayAdapter::code).isEqualTo("A");
		assertThat(registry.find("C")).isEmpty();
	}

	@Test
	void emptyRegistryResolvesNothing() {
		assertThat(new PaymentGatewayRegistry(List.of()).find("A")).isEmpty();
	}

	@Test
	void duplicateCodesFailFast() {
		assertThatThrownBy(() -> new PaymentGatewayRegistry(List.of(adapter("A"), adapter("A"))))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void chargeRequestToStringHidesCredentials() {
		ChargeRequest r = new ChargeRequest(UUID.randomUUID(), "ext", new BigDecimal("1.00"), "USD", "d",
				Map.of("k", "v"), "key-1", "{\"secret\":\"top-secret\"}");
		assertThat(r.toString()).doesNotContain("top-secret");
		assertThat(r.idempotencyKey()).isEqualTo("key-1");
	}

	@Test
	void chargeQueryToStringHidesCredentials() {
		ChargeQuery q = new ChargeQuery("key-1", "{\"secret\":\"top-secret\"}");
		assertThat(q.toString()).doesNotContain("top-secret").contains("key-1");
		assertThat(q.idempotencyKey()).isEqualTo("key-1");
		assertThat(q.credentials()).contains("top-secret");
	}

	@Test
	void adaptersCannotLookUpChargesByDefault() {
		assertThat(adapter("A").queryStatus(new ChargeQuery("key-1", "{}"))).isEmpty();
	}

	@Test
	void chargeResultFactories() {
		assertThat(ChargeResult.approved("r").outcome()).isEqualTo(ChargeResult.Outcome.APPROVED);
		assertThat(ChargeResult.declined("r").outcome()).isEqualTo(ChargeResult.Outcome.DECLINED);
		assertThat(ChargeResult.failed(null).outcome()).isEqualTo(ChargeResult.Outcome.FAILED);
		assertThat(ChargeResult.approved("r").gatewayReference()).isEqualTo("r");
	}
}
