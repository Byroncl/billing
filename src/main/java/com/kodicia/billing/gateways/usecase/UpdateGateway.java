package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.service.GatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UpdateGateway {

	private final GatewayService service;

	public UpdateGateway(GatewayService service) {
		this.service = service;
	}

	/** Partial update of name/description; the code is immutable. */
	public Gateway execute(UUID publicId, String name, String description) {
		Gateway gateway = service.findOrThrow(publicId);
		gateway.update(name, description);
		return service.save(gateway);
	}
}
