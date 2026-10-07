package com.kodicia.billing.configurations.repository;

import com.kodicia.billing.configurations.domain.TenantLimits;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pessimistic row locks (SELECT ... FOR UPDATE) used to serialize per-tenant work. Both methods require an active
 * transaction: the lock lives until it commits or rolls back. The wait is bounded by {@code timeoutMillis}
 * (the {@code jakarta.persistence.lock.timeout} hint); on timeout a
 * {@link org.springframework.dao.PessimisticLockingFailureException} is thrown.
 */
@Repository
public class TenantLockRepository {

	private static final String LOCK_TIMEOUT = "jakarta.persistence.lock.timeout";

	@PersistenceContext
	private EntityManager entityManager;

	/** Locks the tenant's limits row, if there is one. @return whether a limits row existed (and is now locked) */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean lockLimitsRow(Long tenantId, int timeoutMillis) {
		List<TenantLimits> rows = entityManager
				.createQuery("select l from TenantLimits l where l.tenantId = :tenantId", TenantLimits.class)
				.setParameter("tenantId", tenantId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
				.setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
		return !rows.isEmpty();
	}

	/**
	 * Locks the tenant row itself by its internal id. Only the id is selected (no entity is loaded), but the query is
	 * JPQL on purpose: Hibernate applies the lock timeout hint to JPQL/entity queries only. A native
	 * {@code select ... for update} silently ignored it on PostgreSQL and waited for the holder without bound.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockTenantRow(Long tenantId, int timeoutMillis) {
		entityManager.createQuery("select t.id from Tenant t where t.id = :id", Long.class)
				.setParameter("id", tenantId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
				.setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
	}
}
