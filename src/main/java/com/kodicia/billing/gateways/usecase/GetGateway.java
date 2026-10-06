package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.service.GatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetGateway {

	private final GatewayService service;

	public GetGateway(GatewayService service) {
		this.service = service;
	}

	public Gateway execute(UUID publicId) {
		return service.findOrThrow(publicId);
	}
}
