package com.kodicia.billing.roles.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes the row lock of a role. Requires an active transaction (the lock lives until it commits or rolls back). The lock is a
 * JPQL/entity {@code PESSIMISTIC_WRITE} with the {@code jakarta.persistence.lock.timeout} hint on purpose, exactly like
 * {@code GatewayRateStateRepository}: a lock that cannot be taken in time is a
 * {@link org.springframework.dao.PessimisticLockingFailureException} (answered 503, nothing written).
 */
@Repository
public class SuperAdminLockRepository {

	private static final String LOCK_TIMEOUT = "jakarta.persistence.lock.timeout";

	@PersistenceContext
	private EntityManager entityManager;

	/**
	 * Locks the role row and returns whether it exists. Pending changes of the persistence context are flushed first so the
	 * JDBC statements that follow (the holder count) see them.
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the lock cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean lock(UUID rolePublicId, int timeoutMillis) {
		entityManager.flush();
		List<RoleLockRow> rows = entityManager
				.createQuery("select r from RoleLockRow r where r.publicId = :publicId", RoleLockRow.class)
				.setParameter("publicId", rolePublicId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
				.setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
		return !rows.isEmpty();
	}
}
