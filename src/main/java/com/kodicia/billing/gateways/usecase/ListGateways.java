package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import com.kodicia.billing.gateways.service.GatewayService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListGateways {

	private final GatewayService service;

	public ListGateways(GatewayService service) {
		this.service = service;
	}

	public Page<Gateway> execute(GatewayFilter filter, Pageable pageable) {
		return service.search(filter, pageable);
	}
}
