package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.service.GatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class DeactivateGateway {

	private final GatewayService service;

	public DeactivateGateway(GatewayService service) {
		this.service = service;
	}

	/** Idempotent: saves only when the state actually changes. */
	public Gateway execute(UUID publicId) {
		Gateway gateway = service.findOrThrow(publicId);
		if (gateway.deactivate()) {
			service.save(gateway);
		}
		return gateway;
	}
}
