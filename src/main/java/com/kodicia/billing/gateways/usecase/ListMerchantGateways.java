package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import java.util.List;
import org.springframework.stereotype.Component;

/** The gateways a tenant can use right now (enabled for it and active in the catalog), for the merchant API. */
@Component
public class ListMerchantGateways {

	private final TenantGatewayRepository repository;

	public ListMerchantGateways(TenantGatewayRepository repository) {
		this.repository = repository;
	}

	/** Always scoped to the given (authenticated) tenant, ordered by gateway code. */
	public List<TenantGateway> execute(Long tenantId) {
		return repository.findUsableByTenantId(tenantId);
	}
}
