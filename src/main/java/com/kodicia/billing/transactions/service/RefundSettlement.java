package com.kodicia.billing.transactions.service;

import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.webhook.RefundWebhookEnqueuer;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only code that changes the state of a refund after it was requested. Every method is ONE short database transaction that
 * takes the refunded transaction's row lock FIRST (see {@link TransactionLock}), reads the refund AFTER the lock, and applies a
 * result only from a non-final state, so a result can never be applied twice and a completion can never race a request that is
 * deciding what is still refundable. Completing a refund adds its amount to {@code transactions.refunded_amount} in that same
 * database transaction as the refund's own state and its history event. The transaction status is never touched. Never called
 * around a provider call: the job handler calls it before and after, never during.
 */
@Service
public class RefundSettlement {

	private final RefundRepository refunds;
	private final TransactionRepository transactions;
	private final TransactionLock lock;
	private final TransactionRecorder recorder;
	private final RefundWebhookEnqueuer webhooks;
	private final Clock clock;

	public RefundSettlement(RefundRepository refunds, TransactionRepository transactions, TransactionLock lock,
			TransactionRecorder recorder, RefundWebhookEnqueuer webhooks, Clock clock) {
		this.webhooks = webhooks;
		this.refunds = refunds;
		this.transactions = transactions;
		this.lock = lock;
		this.recorder = recorder;
		this.clock = clock;
	}

	/** The refund and its locked transaction, as read under the lock. */
	private record Locked(Refund refund, Transaction transaction) {
	}

	private Optional<Locked> lockAndLoad(Long refundId) {
		Long transactionId = refunds.findTransactionIdById(refundId).orElse(null);
		if (transactionId == null) {
			return Optional.empty();
		}
		Transaction transaction = lock.acquire(transactionId).orElse(null);
		if (transaction == null) {
			return Optional.empty();
		}
		return refunds.findById(refundId).map(refund -> new Locked(refund, transaction));
	}

	/**
	 * REQUESTED to PROCESSING: a worker is about to call the provider.
	 *
	 * @return true when the refund is now (or already was) PROCESSING and may be sent to the provider; false when it is final or
	 *         does not exist, in which case nothing may be sent
	 */
	@Transactional
	public boolean markProcessing(Long refundId) {
		Locked locked = lockAndLoad(refundId).orElse(null);
		if (locked == null) {
			return false;
		}
		Refund refund = locked.refund();
		if (refund.markProcessing(clock.instant())) {
			refunds.saveAndFlush(refund);
		}
		return refund.getStatus() == RefundStatus.PROCESSING;
	}

	/**
	 * The provider confirmed the reversal: the refund is COMPLETED, its amount is added to the transaction's refunded amount and the
	 * REFUND_COMPLETED event is written, all in this one database transaction.
	 *
	 * @return true when applied; false when the refund was already final (nothing is written)
	 */
	@Transactional
	public boolean complete(Long refundId) {
		Locked locked = lockAndLoad(refundId).orElse(null);
		if (locked == null) {
			return false;
		}
		Instant now = clock.instant();
		Refund refund = locked.refund();
		Transaction transaction = locked.transaction();
		if (!refund.complete(now)) {
			return false;
		}
		transaction.addRefunded(refund.getAmount(), now);
		refunds.saveAndFlush(refund);
		transactions.saveAndFlush(transaction);
		recorder.recordRefund(transaction, EventType.REFUND_COMPLETED, ReasonCode.REFUND_PROVIDER_CONFIRMED, Source.WORKER);
		afterSettled(refund, transaction);
		return true;
	}

	/**
	 * The refund cannot be made: it is FAILED with its fixed code, nothing is added to the refunded amount (its reservation is
	 * released simply by leaving the in-flight states) and the REFUND_FAILED event is written.
	 *
	 * @param source WORKER when the job decided, SYSTEM when the job ran out of attempts or time
	 * @return true when applied; false when the refund was already final (nothing is written)
	 */
	@Transactional
	public boolean fail(Long refundId, RefundFailureCode code, Source source) {
		Locked locked = lockAndLoad(refundId).orElse(null);
		if (locked == null) {
			return false;
		}
		Refund refund = locked.refund();
		if (!refund.fail(code, clock.instant())) {
			return false;
		}
		refunds.saveAndFlush(refund);
		recorder.recordRefund(locked.transaction(), EventType.REFUND_FAILED, code.eventReason(), source);
		afterSettled(refund, locked.transaction());
		return true;
	}

	/**
	 * Runs once per settlement, in the SAME database transaction, right after the refund reached COMPLETED or FAILED and its event
	 * was written: queues the {@code refund.completed} or {@code refund.failed} webhook (so the job exists if and only if the
	 * settlement commits, and a result applied twice, which {@link Refund#complete} and {@link Refund#fail} refuse, can never queue
	 * twice) and counts the settlement in {@code kodicia_refunds_total}. The count is made here, not after the commit: this is the
	 * last statement of a short transaction whose writes were already flushed, so a rollback after it is not a realistic path.
	 */
	private void afterSettled(Refund refund, Transaction transaction) {
		webhooks.enqueueFor(refund);
		KodiciaMetrics.refundSettled(refund.getStatus().name().toLowerCase());
	}
}
