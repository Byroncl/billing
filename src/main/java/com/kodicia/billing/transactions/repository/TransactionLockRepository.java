package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.Transaction;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pessimistic row lock of a TRANSACTION row (SELECT ... FOR UPDATE) that serializes everything that decides or changes what is
 * refundable: a refund request and the settlement of a refund. Like {@code TenantLockRepository} it is a JPQL/entity query on
 * purpose: Hibernate applies the {@code jakarta.persistence.lock.timeout} hint to JPQL queries only, a native
 * {@code select ... for update} silently ignored it on PostgreSQL and waited without bound. A wait over the timeout is a
 * {@link org.springframework.dao.PessimisticLockingFailureException} (answered 503, nothing written). Requires an active
 * transaction: the lock lives until it commits or rolls back.
 */
@Repository
public class TransactionLockRepository {

	private static final String LOCK_TIMEOUT = "jakarta.persistence.lock.timeout";

	@PersistenceContext
	private EntityManager entityManager;

	/** Locks and returns the transaction of the tenant with this public id; empty when there is none (other tenants' ones included). */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Transaction> lockByPublicId(UUID publicId, Long tenantId, int timeoutMillis) {
		List<Transaction> rows = entityManager
				.createQuery("select t from Transaction t where t.publicId = :publicId and t.tenantId = :tenantId",
						Transaction.class)
				.setParameter("publicId", publicId).setParameter("tenantId", tenantId)
				.setLockMode(LockModeType.PESSIMISTIC_WRITE).setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
		return rows.stream().findFirst();
	}

	/** Locks and returns the transaction with this public id of ANY tenant (staff only); empty when there is none. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Transaction> lockByPublicIdOfAnyTenant(UUID publicId, int timeoutMillis) {
		List<Transaction> rows = entityManager
				.createQuery("select t from Transaction t where t.publicId = :publicId", Transaction.class)
				.setParameter("publicId", publicId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
				.setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
		return rows.stream().findFirst();
	}

	/** Locks and returns the transaction with this internal id; empty when there is none. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Transaction> lockById(Long id, int timeoutMillis) {
		List<Transaction> rows = entityManager
				.createQuery("select t from Transaction t where t.id = :id", Transaction.class)
				.setParameter("id", id).setLockMode(LockModeType.PESSIMISTIC_WRITE)
				.setHint(LOCK_TIMEOUT, timeoutMillis).getResultList();
		return rows.stream().findFirst();
	}
}
