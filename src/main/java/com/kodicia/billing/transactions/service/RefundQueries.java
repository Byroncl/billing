package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundNotFoundException;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped reads of refunds, plus the additive figures of the transaction views. A refund of another tenant is as unknown as
 * a missing one. A constant number of statements whatever the number of rows: the refundable figures of a whole page of
 * transactions come from ONE grouped query.
 */
@Service
@Transactional(readOnly = true)
public class RefundQueries {

	/** A refund with the public id of its transaction (the internal ids never leave the service). */
	public record RefundView(Refund refund, UUID transactionPublicId) {
	}

	/**
	 * What a transaction view adds: {@code refunded} (COMPLETED refunds) and {@code refundable} (what can still be asked for:
	 * amount minus refunded minus the refunds still in flight, 0 unless the transaction is APPROVED). It ignores the provider's time
	 * window and capabilities: those are checked, and refused with a 409, when a refund is requested.
	 */
	public record Figures(BigDecimal refunded, BigDecimal refundable) {

		public static final Figures NONE = new Figures(BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2));
	}

	private final RefundRepository refunds;
	private final TransactionRepository transactions;

	public RefundQueries(RefundRepository refunds, TransactionRepository transactions) {
		this.refunds = refunds;
		this.transactions = transactions;
	}

	/**
	 * The refunds of one transaction of the tenant, oldest first.
	 *
	 * @throws TransactionNotFoundException for an unknown transaction or another tenant's
	 */
	public List<RefundView> ofTransaction(Long tenantId, UUID transactionPublicId) {
		Transaction transaction = transactions.findByPublicIdAndTenantId(transactionPublicId, tenantId)
				.orElseThrow(TransactionNotFoundException::new);
		return refunds.findByTransactionIdOrderByCreatedAtAscIdAsc(transaction.getId()).stream()
				.map(refund -> new RefundView(refund, transaction.getPublicId())).toList();
	}

	/** @throws RefundNotFoundException for an unknown refund or another tenant's */
	public RefundView get(Long tenantId, UUID refundPublicId) {
		Refund refund = refunds.findByPublicIdAndTenantId(refundPublicId, tenantId).orElseThrow(RefundNotFoundException::new);
		UUID transactionPublicId = transactions.findById(refund.getTransactionId())
				.orElseThrow(RefundNotFoundException::new).getPublicId();
		return new RefundView(refund, transactionPublicId);
	}

	/** The figures of one transaction. */
	public Figures figures(Transaction transaction) {
		return figures(List.of(transaction)).get(transaction.getId());
	}

	/** The figures of every transaction of a page, keyed by internal id: one grouped statement. */
	public Map<Long, Figures> figures(Collection<Transaction> page) {
		List<Long> approved = page.stream().filter(t -> t.getStatus() == TransactionStatus.APPROVED).map(Transaction::getId)
				.toList();
		Map<Long, BigDecimal> inFlight = new HashMap<>();
		if (!approved.isEmpty()) {
			refunds.sumByTransactionsAndStatus(approved, RefundStatus.IN_FLIGHT)
					.forEach(row -> inFlight.put((Long) row[0], (BigDecimal) row[1]));
		}
		return page.stream().collect(Collectors.toMap(Transaction::getId, t -> {
			if (t.getStatus() != TransactionStatus.APPROVED) {
				return new Figures(t.getRefundedAmount().setScale(2), BigDecimal.ZERO.setScale(2));
			}
			BigDecimal left = t.getAmount().subtract(t.getRefundedAmount())
					.subtract(inFlight.getOrDefault(t.getId(), BigDecimal.ZERO));
			return new Figures(t.getRefundedAmount().setScale(2),
					(left.signum() < 0 ? BigDecimal.ZERO : left).setScale(2));
		}));
	}
}
