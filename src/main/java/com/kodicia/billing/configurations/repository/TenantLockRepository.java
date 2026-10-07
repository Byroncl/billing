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
	 * Locks the tenant row itself by its internal id, through a native statement so that no code of the tenants
	 * module is involved and no entity is loaded.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockTenantRow(Long tenantId, int timeoutMillis) {
		entityManager.createNativeQuery("select id from tenants where id = :id for update")
				.setParameter("id", tenantId).setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
	}
}
