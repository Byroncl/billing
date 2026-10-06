package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;

/** Composable specifications for transaction listing. Always scoped to one tenant; filters are ANDed. */
public final class TransactionSpecifications {

	private TransactionSpecifications() {
	}

	public static Specification<Transaction> from(Long tenantId, TransactionFilter filter) {
		List<Specification<Transaction>> specs = new ArrayList<>();
		specs.add((root, q, cb) -> cb.equal(root.<Long>get("tenantId"), tenantId));
		if (filter.status() != null) {
			specs.add((root, q, cb) -> cb.equal(root.get("status"), filter.status()));
		}
		if (filter.externalId() != null && !filter.externalId().isBlank()) {
			specs.add((root, q, cb) -> cb.equal(root.<String>get("externalId"), filter.externalId()));
		}
		if (filter.gatewayCode() != null && !filter.gatewayCode().isBlank()) {
			specs.add((root, q, cb) -> {
				Subquery<Long> sub = q.subquery(Long.class);
				Root<TenantGateway> tg = sub.from(TenantGateway.class);
				sub.select(tg.<Long>get("id")).where(cb.equal(tg.<Long>get("tenantId"), tenantId),
						cb.equal(tg.get("gateway").<String>get("code"), filter.gatewayCode()));
				return root.<Long>get("tenantGatewayId").in(sub);
			});
		}
		if (filter.createdFrom() != null) {
			specs.add((root, q, cb) -> cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), filter.createdFrom()));
		}
		if (filter.createdTo() != null) {
			specs.add((root, q, cb) -> cb.lessThanOrEqualTo(root.<Instant>get("createdAt"), filter.createdTo()));
		}
		return Specification.allOf(specs);
	}
}
