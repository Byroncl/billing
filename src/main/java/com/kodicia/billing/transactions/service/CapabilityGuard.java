package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.CapabilityUnavailableException;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The one place shared code asks "may this tenant use this optional gateway feature?" BEFORE calling it on an adapter
 * (reversal, partial refund, bank catalog, ...). It knows no provider: a feature is available when the gateway's adapter
 * declares the capability in code (the source of truth, never the mirror column) and the tenant did not disable it.
 * Otherwise {@link CapabilityUnavailableException} is thrown and answered as a documented 422 problem document.
 *
 * <p>Typical use: {@code guard.require(tenantGateway, Capability.PARTIAL_REFUND);} then call the adapter.
 */
@Component
public class CapabilityGuard {

	private final PaymentGatewayRegistry registry;

	public CapabilityGuard(PaymentGatewayRegistry registry) {
		this.registry = registry;
	}

	/** @throws CapabilityUnavailableException when the adapter lacks the capability or the tenant disabled it */
	public void require(TenantGateway tenantGateway, Capability capability) {
		if (!isAvailable(tenantGateway, capability)) {
			throw new CapabilityUnavailableException(capability);
		}
	}

	public boolean isAvailable(TenantGateway tenantGateway, Capability capability) {
		return effective(tenantGateway).map(document -> document.supports(capability)).orElse(false);
	}

	/**
	 * What the tenant effectively has on its gateway: the adapter's document minus the tenant's restrictions; empty
	 * when no adapter is registered for the gateway.
	 */
	public Optional<GatewayCapabilities> effective(TenantGateway tenantGateway) {
		return registry.find(tenantGateway.getGateway().getCode()).map(PaymentGatewayAdapter::capabilities)
				.map(document -> document.without(tenantGateway.disabledCapabilities()));
	}
}
