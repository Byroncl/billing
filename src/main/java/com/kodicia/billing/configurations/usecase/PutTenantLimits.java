package com.kodicia.billing.configurations.usecase;

import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.service.TenantLimitsService;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Upsert with full replacement: creates the row lazily, null clears a limit; domain rules are enforced by the entity. */
@Component
public class PutTenantLimits {

	private final TenantLimitsService service;

	public PutTenantLimits(TenantLimitsService service) {
		this.service = service;
	}

	@Transactional
	public TenantLimits execute(UUID tenantPublicId, BigDecimal maxTransactionAmount,
			Integer monthlyTransactionCountLimit, BigDecimal monthlyTransactionAmountLimit) {
		TenantLimits limits = service.find(tenantPublicId)
				.orElseGet(() -> TenantLimits.create(service.resolveTenantId(tenantPublicId)));
		limits.replace(maxTransactionAmount, monthlyTransactionCountLimit, monthlyTransactionAmountLimit);
		return service.save(limits);
	}
}
