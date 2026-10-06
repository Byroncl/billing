package com.kodicia.billing.gateways.repository;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

/** Specifications for a tenant's gateway listing. Always scoped to one tenant; filters are ANDed. */
public final class TenantGatewaySpecifications {

	private TenantGatewaySpecifications() {
	}

	public static Specification<TenantGateway> from(Long tenantId, TenantGatewayFilter filter) {
		List<Specification<TenantGateway>> specs = new ArrayList<>();
		specs.add((root, q, cb) -> cb.equal(root.<Long>get("tenantId"), tenantId));
		if (filter.enabled() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("enabled"), filter.enabled()));
		}
		if (filter.gatewayCode() != null && !filter.gatewayCode().isBlank()) {
			String pattern = GatewaySpecifications.pattern(filter.gatewayCode());
			specs.add((root, q, cb) -> cb.like(cb.lower(root.get("gateway").<String>get("code")), pattern, '\\'));
		}
		return Specification.allOf(specs);
	}
}
