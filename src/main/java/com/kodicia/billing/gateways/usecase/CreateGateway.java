package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.service.GatewayService;
import org.springframework.stereotype.Component;

@Component
public class CreateGateway {

	private final GatewayService service;

	public CreateGateway(GatewayService service) {
		this.service = service;
	}

	/** Creates an active catalog gateway; the code must be unique. */
	public Gateway execute(String code, String name, String description) {
		service.assertCodeAvailable(code);
		return service.save(Gateway.create(code, name, description));
	}
}
