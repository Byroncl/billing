package com.kodicia.billing.transactions.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.repository.TenantLimitsRepository;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.MonthWindow;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Enforces the tenant's configured limits for a prospective charge. The month is the calendar month in
 * {@link BillingConstants#ZONE}; only the transactions in
 * {@link TransactionStatus#COUNTED_FOR_LIMITS} count (in-flight ones and APPROVED), so a canceled, expired, declined or
 * failed payment frees its quota. Unset limits are not enforced.
 */
@Component
public class LimitsEnforcer {

	private final TransactionRepository transactions;
	private final TenantLimitsRepository limits;
	private final Clock clock;

	public LimitsEnforcer(TransactionRepository transactions, TenantLimitsRepository limits, Clock clock) {
		this.transactions = transactions;
		this.limits = limits;
		this.clock = clock;
	}

	/** In-flight + APPROVED usage of the tenant in the current Guayaquil month (what the monthly limits count). */
	public record Usage(long count, BigDecimal amount, BigDecimal refunded) {
	}

	/** The current calendar month in {@link BillingConstants#ZONE}. */
	public MonthWindow currentWindow() {
		return MonthWindow.containing(clock.instant(), BillingConstants.ZONE);
	}

	/**
	 * Usage of the current month, computed with the same rule {@link #check} enforces (the same statuses, window and NET amount),
	 * in ONE statement: the count (not reduced by refunds), the amount net of COMPLETED refunds and the refunded part.
	 */
	public Usage usage(Long tenantId) {
		MonthWindow window = currentWindow();
		Object[] row = transactions
				.usageInWindow(tenantId, TransactionStatus.COUNTED_FOR_LIMITS, window.from(), window.to()).get(0);
		return new Usage(((Number) row[0]).longValue(), (BigDecimal) row[1], (BigDecimal) row[2]);
	}

	private long countUsed(Long tenantId, MonthWindow window) {
		return transactions.countInWindow(tenantId, TransactionStatus.COUNTED_FOR_LIMITS, window.from(), window.to());
	}

	private BigDecimal amountUsed(Long tenantId, MonthWindow window) {
		return transactions.sumInWindow(tenantId, TransactionStatus.COUNTED_FOR_LIMITS, window.from(), window.to());
	}

	/** @throws LimitExceededException naming the first limit the new {@code amount} would break */
	public void check(Long tenantId, BigDecimal amount) {
		Optional<TenantLimits> found = limits.findByTenantId(tenantId);
		if (found.isEmpty()) {
			return;
		}
		TenantLimits l = found.get();
		if (l.getMaxTransactionAmount() != null && amount.compareTo(l.getMaxTransactionAmount()) > 0) {
			throw new LimitExceededException("maxTransactionAmount",
					"The amount exceeds the maxTransactionAmount limit of " + l.getMaxTransactionAmount());
		}
		if (l.getMonthlyTransactionCountLimit() == null && l.getMonthlyTransactionAmountLimit() == null) {
			return;
		}
		MonthWindow window = currentWindow();
		if (l.getMonthlyTransactionCountLimit() != null) {
			long count = countUsed(tenantId, window);
			if (count + 1 > l.getMonthlyTransactionCountLimit()) {
				throw new LimitExceededException("monthlyTransactionCountLimit",
						"The monthlyTransactionCountLimit of " + l.getMonthlyTransactionCountLimit()
								+ " transactions would be exceeded");
			}
		}
		if (l.getMonthlyTransactionAmountLimit() != null) {
			BigDecimal sum = amountUsed(tenantId, window);
			if (sum.add(amount).compareTo(l.getMonthlyTransactionAmountLimit()) > 0) {
				throw new LimitExceededException("monthlyTransactionAmountLimit",
						"The monthlyTransactionAmountLimit of " + l.getMonthlyTransactionAmountLimit()
								+ " would be exceeded");
			}
		}
	}
}
