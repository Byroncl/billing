package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.domain.GatewayRateState;
import com.kodicia.billing.transactions.repository.GatewayRateStateRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes the pessimistic lock of a tenant gateway's {@link GatewayRateState} row, creating the row on first use. Like
 * {@link TenantLimitLock} it must run inside the caller's database transaction and nothing slow (gateway calls, HTTP) may run
 * while it is held.
 *
 * <p><b>Lock order (never reversed anywhere):</b> the TENANT lock ({@link TenantLimitLock}) first, THEN this row. The pay takes
 * the tenant lock as the first statement of its transaction and this row right after the checks; no code path takes the tenant
 * lock while holding a rate state row, so two requests can never wait for each other in a cycle. Paths that only need this
 * row (the status-query budget) take no tenant lock at all.
 *
 * <p><b>Lazy creation.</b> The row is created by {@code INSERT ... ON CONFLICT DO NOTHING} followed by the locking select, so
 * any number of first uses at once end with exactly one row and no failed statement: the loser of the race simply locks the
 * winner's row (after the winner commits, since the row is only visible then). No unique violation can abort the transaction.
 * The wait is bounded by the same {@code kodicia.limits.lock-timeout-ms} as the tenant lock; a timeout is a
 * {@link org.springframework.dao.PessimisticLockingFailureException} (answered 503, nothing written).
 */
@Component
public class GatewayRateStateLock {

	private final GatewayRateStateRepository states;
	private final int timeoutMillis;

	public GatewayRateStateLock(GatewayRateStateRepository states,
			@Value("${kodicia.limits.lock-timeout-ms:10000}") int timeoutMillis) {
		this.states = states;
		this.timeoutMillis = timeoutMillis;
	}

	/**
	 * Locks (creating it first if needed) and returns the state row of the tenant gateway. Changes made to the returned entity
	 * are written when the caller's transaction commits.
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the lock cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public GatewayRateState acquire(Long tenantGatewayId) {
		return states.lock(tenantGatewayId, timeoutMillis).orElseGet(() -> {
			states.insertIfAbsent(tenantGatewayId);
			return states.lock(tenantGatewayId, timeoutMillis).orElseThrow(
					() -> new IllegalStateException("The gateway rate state row cannot be created"));
		});
	}
}
