package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.service.GatewayCapabilitySource;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Answers the gateways module's capability questions from the registered adapters (the source of truth). */
@Component
public class AdapterCapabilitySource implements GatewayCapabilitySource {

	private final PaymentGatewayRegistry registry;

	public AdapterCapabilitySource(PaymentGatewayRegistry registry) {
		this.registry = registry;
	}

	@Override
	public Optional<GatewayCapabilities> capabilitiesOf(String gatewayCode) {
		return registry.find(gatewayCode).map(PaymentGatewayAdapter::capabilities);
	}
}
