package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.GatewayRateState;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Locked access to the {@link GatewayRateState} rows. Both methods require an active transaction (the row lock lives until it
 * commits or rolls back). The lock is a JPQL/entity {@code PESSIMISTIC_WRITE} with the
 * {@code jakarta.persistence.lock.timeout} hint on purpose, exactly like {@code TenantLockRepository}: Hibernate applies the
 * hint to JPQL queries only, a native {@code select ... for update} ignored it on PostgreSQL and waited without bound.
 */
@Repository
public class GatewayRateStateRepository {

	private static final String LOCK_TIMEOUT = "jakarta.persistence.lock.timeout";

	@PersistenceContext
	private EntityManager entityManager;

	/**
	 * Locks the state row of the tenant gateway and returns it, or empty when it does not exist yet.
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the lock cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<GatewayRateState> lock(Long tenantGatewayId, int timeoutMillis) {
		List<GatewayRateState> rows = entityManager
				.createQuery("select s from GatewayRateState s where s.tenantGatewayId = :id", GatewayRateState.class)
				.setParameter("id", tenantGatewayId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
				.setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
		return rows.stream().findFirst();
	}

	/**
	 * Creates the row when it does not exist. {@code ON CONFLICT DO NOTHING} (valid on H2 in PostgreSQL mode and on PostgreSQL)
	 * makes losing the creation race a no-op instead of a unique violation, so the caller's transaction is never left aborted.
	 * On PostgreSQL a statement that conflicts with a not yet committed insert of the same key waits for that transaction to end
	 * (a few milliseconds: it only creates the row and commits).
	 *
	 * @return true when this call created the row
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean insertIfAbsent(Long tenantGatewayId) {
		return entityManager.createNativeQuery(
				"insert into gateway_rate_state (tenant_gateway_id, version) values (:id, 0) on conflict do nothing")
				.setParameter("id", tenantGatewayId).executeUpdate() == 1;
	}
}
