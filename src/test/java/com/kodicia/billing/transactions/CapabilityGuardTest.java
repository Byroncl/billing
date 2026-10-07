package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.CapabilityUnavailableException;
import com.kodicia.billing.transactions.service.CapabilityGuard;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The guard shared code calls before an optional adapter feature; the first real user is the refunds task. */
class CapabilityGuardTest {

	private static PaymentGatewayAdapter adapter(String code, Capability... supported) {
		GatewayCapabilities.Builder builder = GatewayCapabilities.builder().currencies("USD");
		for (Capability capability : supported) {
			builder.support(capability);
		}
		GatewayCapabilities document = builder.build();
		return new PaymentGatewayAdapter() {
			@Override
			public String code() {
				return code;
			}

			@Override
			public ChargeResult charge(ChargeRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public GatewayCapabilities capabilities() {
				return document;
			}
		};
	}

	private static TenantGateway entry(String code, Capability... disabled) {
		TenantGateway tg = TenantGateway.create(7L, Gateway.create(code, code, null), "ENC");
		tg.replaceDisabledCapabilities(Set.of(disabled));
		return tg;
	}

	private final CapabilityGuard guard = new CapabilityGuard(new PaymentGatewayRegistry(
			List.of(adapter("WITH", Capability.PARTIAL_REFUND, Capability.REVERSAL), adapter("WITHOUT"))));

	@Test
	void aSupportedAndNotDisabledCapabilityPasses() {
		assertThatCode(() -> guard.require(entry("WITH"), Capability.PARTIAL_REFUND)).doesNotThrowAnyException();
		assertThat(guard.isAvailable(entry("WITH"), Capability.PARTIAL_REFUND)).isTrue();
	}

	@Test
	void aCapabilityTheAdapterLacksIsRefused() {
		assertThatThrownBy(() -> guard.require(entry("WITHOUT"), Capability.PARTIAL_REFUND))
				.isInstanceOf(CapabilityUnavailableException.class)
				.hasMessage("The gateway does not support this operation for this tenant.")
				.extracting(e -> ((CapabilityUnavailableException) e).capability()).isEqualTo(Capability.PARTIAL_REFUND);
		assertThat(guard.isAvailable(entry("WITHOUT"), Capability.PARTIAL_REFUND)).isFalse();
	}

	@Test
	void aCapabilityTheTenantDisabledIsRefusedEvenThoughTheAdapterHasIt() {
		TenantGateway restricted = entry("WITH", Capability.PARTIAL_REFUND);

		assertThatThrownBy(() -> guard.require(restricted, Capability.PARTIAL_REFUND))
				.isInstanceOf(CapabilityUnavailableException.class)
				.hasMessage("The gateway does not support this operation for this tenant.");
		// Only the disabled capability is affected.
		assertThatCode(() -> guard.require(restricted, Capability.REVERSAL)).doesNotThrowAnyException();
	}

	@Test
	void aGatewayWithoutAnAdapterSupportsNothing() {
		assertThatThrownBy(() -> guard.require(entry("UNKNOWN"), Capability.LINK_PAYMENT))
				.isInstanceOf(CapabilityUnavailableException.class);
		assertThat(guard.isAvailable(entry("UNKNOWN"), Capability.LINK_PAYMENT)).isFalse();
	}

	@Test
	void theGuardTrustsTheAdapterNotTheMirrorColumn() {
		// A stale mirror claiming REVERSAL for an adapter that does not declare it changes nothing.
		TenantGateway stale = entry("WITHOUT");
		stale.getGateway().replaceCapabilities(GatewayCapabilities.builder().currencies("USD")
				.support(Capability.PARTIAL_REFUND).build(), java.time.Instant.now());

		assertThatThrownBy(() -> guard.require(stale, Capability.PARTIAL_REFUND))
				.isInstanceOf(CapabilityUnavailableException.class);
	}

	@Test
	void theEffectiveDocumentIsTheAdaptersMinusTheTenantsRestrictions() {
		assertThat(guard.effective(entry("WITH", Capability.REVERSAL)).orElseThrow().supported().keySet())
				.containsExactly(Capability.PARTIAL_REFUND);
		assertThat(guard.effective(entry("UNKNOWN"))).isEmpty();
	}
}
