package com.kodicia.billing.transactions.service;

import com.kodicia.billing.configurations.repository.TenantLockRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Serializes the check-and-insert of the monthly limits per tenant. It is taken as the FIRST statement of the
 * database transaction that creates a checkout session or opens a transaction (pay) and is released when that
 * transaction commits or rolls back, so nothing slow (gateway calls, HTTP) may ever run inside it.
 *
 * <p>Lock order: the tenant's limits row when it exists, otherwise the tenant row. Only ONE row is ever locked per
 * tenant and always before any idempotency key or session/transaction insert, so two requests can never wait for
 * each other in a cycle; requests of different tenants lock different rows and never wait for each other.
 */
@Component
public class TenantLimitLock {

	private final TenantLockRepository locks;
	private final int timeoutMillis;

	public TenantLimitLock(TenantLockRepository locks,
			@Value("${kodicia.limits.lock-timeout-ms:10000}") int timeoutMillis) {
		this.locks = locks;
		this.timeoutMillis = timeoutMillis;
	}

	/**
	 * Takes the lock for the tenant (a no-op when this transaction already holds it).
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when it cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void acquire(Long tenantId) {
		if (!locks.lockLimitsRow(tenantId, timeoutMillis)) {
			locks.lockTenantRow(tenantId, timeoutMillis);
		}
	}
}
