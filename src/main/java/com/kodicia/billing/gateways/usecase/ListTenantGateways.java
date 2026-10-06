package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListTenantGateways {

	private final TenantGatewayService service;

	public ListTenantGateways(TenantGatewayService service) {
		this.service = service;
	}

	public Page<TenantGateway> execute(UUID tenantPublicId, TenantGatewayFilter filter, Pageable pageable) {
		return service.search(tenantPublicId, filter, pageable);
	}
}
