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
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Enforces the tenant's configured limits for a prospective charge. The month is the calendar month in
 * {@link BillingConstants#ZONE}; only PENDING and APPROVED transactions count. Unset limits are not enforced.
 */
@Component
public class LimitsEnforcer {

	private static final List<TransactionStatus> COUNTED = List.of(TransactionStatus.PENDING,
			TransactionStatus.APPROVED);

	private final TransactionRepository transactions;
	private final TenantLimitsRepository limits;
	private final Clock clock;

	public LimitsEnforcer(TransactionRepository transactions, TenantLimitsRepository limits, Clock clock) {
		this.transactions = transactions;
		this.limits = limits;
		this.clock = clock;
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
		MonthWindow window = MonthWindow.containing(clock.instant(), BillingConstants.ZONE);
		if (l.getMonthlyTransactionCountLimit() != null) {
			long count = transactions.countInWindow(tenantId, COUNTED, window.from(), window.to());
			if (count + 1 > l.getMonthlyTransactionCountLimit()) {
				throw new LimitExceededException("monthlyTransactionCountLimit",
						"The monthlyTransactionCountLimit of " + l.getMonthlyTransactionCountLimit()
								+ " transactions would be exceeded");
			}
		}
		if (l.getMonthlyTransactionAmountLimit() != null) {
			BigDecimal sum = transactions.sumInWindow(tenantId, COUNTED, window.from(), window.to());
			if (sum.add(amount).compareTo(l.getMonthlyTransactionAmountLimit()) > 0) {
				throw new LimitExceededException("monthlyTransactionAmountLimit",
						"The monthlyTransactionAmountLimit of " + l.getMonthlyTransactionAmountLimit()
								+ " would be exceeded");
			}
		}
	}
}
