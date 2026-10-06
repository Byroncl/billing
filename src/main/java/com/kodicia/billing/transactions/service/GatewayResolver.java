package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import com.kodicia.billing.transactions.domain.GatewayUnavailableException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

/** Resolves the tenant's usable gateways (catalog-active and tenant-enabled) for the transactions module. */
@Component
public class GatewayResolver {

	private static final String UNAVAILABLE = "The gateway is not available for this tenant";

	private final TenantGatewayRepository tenantGateways;

	public GatewayResolver(TenantGatewayRepository tenantGateways) {
		this.tenantGateways = tenantGateways;
	}

	/** @throws GatewayUnavailableException when unknown, inactive in the catalog or not enabled for the tenant */
	public TenantGateway resolveUsable(Long tenantId, String gatewayCode) {
		Specification<TenantGateway> spec = (root, q, cb) -> cb.and(cb.equal(root.<Long>get("tenantId"), tenantId),
				cb.equal(root.get("gateway").<String>get("code"), gatewayCode));
		return tenantGateways.findOne(spec).filter(GatewayResolver::usable)
				.orElseThrow(() -> new GatewayUnavailableException(UNAVAILABLE));
	}

	/** Re-validates a previously resolved tenant gateway (it may have been disabled since). */
	public TenantGateway requireUsable(Long tenantGatewayId, Long tenantId) {
		return tenantGateways.findById(tenantGatewayId)
				.filter(tg -> tg.getTenantId().equals(tenantId) && usable(tg))
				.orElseThrow(() -> new GatewayUnavailableException(UNAVAILABLE));
	}

	/** Catalog codes keyed by tenant gateway internal id (single query). */
	public Map<Long, TenantGateway> byIds(Collection<Long> tenantGatewayIds) {
		Map<Long, TenantGateway> result = new HashMap<>();
		tenantGateways.findAllById(tenantGatewayIds).forEach(tg -> result.put(tg.getId(), tg));
		return result;
	}

	private static boolean usable(TenantGateway tg) {
		return tg.isEnabled() && tg.getGateway().isActive();
	}
}
