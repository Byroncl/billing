package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.TransactionLockRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The per-transaction pessimistic lock behind refunds: it serializes everything that decides or changes what is refundable
 * (a refund request reading the refundable amount, the settlement of a refund adding to {@code refunded_amount}), so concurrent
 * refunds can never promise or pay more than the transaction holds. Same pattern as {@link TenantLimitLock}: the lock is the FIRST
 * statement of the caller's database transaction, lives until it commits or rolls back, is bounded by
 * {@code kodicia.limits.lock-timeout-ms} (a timeout is a {@link org.springframework.dao.PessimisticLockingFailureException},
 * answered 503, nothing written) and nothing slow (a provider call, HTTP) may ever run while it is held.
 *
 * <p><b>Lock order.</b> Only ONE row is ever locked by this class and nothing here takes the tenant lock or a gateway row, so it
 * cannot take part in a wait cycle with them; requests for different transactions never wait for each other.
 */
@Component
public class TransactionLock {

	private final TransactionLockRepository locks;
	private final int timeoutMillis;

	@Autowired
	public TransactionLock(TransactionLockRepository locks,
			@Value("${kodicia.limits.lock-timeout-ms:10000}") int timeoutMillis) {
		this.locks = locks;
		this.timeoutMillis = timeoutMillis;
	}

	/**
	 * Locks and returns the transaction of {@code tenantId} with this public id (empty when there is none, which includes another
	 * tenant's transaction).
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when it cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Transaction> acquire(UUID publicId, Long tenantId) {
		return locks.lockByPublicId(publicId, tenantId, timeoutMillis);
	}

	/**
	 * Locks and returns the transaction with this public id of ANY tenant: the staff path only (the merchant path always passes its
	 * own tenant through {@link #acquire(UUID, Long)}).
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when it cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Transaction> acquireOfAnyTenant(UUID publicId) {
		return locks.lockByPublicIdOfAnyTenant(publicId, timeoutMillis);
	}

	/**
	 * Locks and returns the transaction with this internal id (used by the settlement, which knows the refund).
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when it cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Transaction> acquire(Long transactionId) {
		return locks.lockById(transactionId, timeoutMillis);
	}
}
