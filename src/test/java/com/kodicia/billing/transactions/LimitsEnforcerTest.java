package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.MonthWindow;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.LimitsEnforcer;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

public class LimitsEnforcerTest extends TransactionsTestSupport {

	// 2026-03-01T03:30Z is still Feb 28 22:30 in Guayaquil (UTC-5).
	static final Instant LATE_FEB_LOCAL = Instant.parse("2026-03-01T03:30:00Z");

	@Test
	void monthWindowFollowsGuayaquilCalendar() {
		MonthWindow w = MonthWindow.containing(LATE_FEB_LOCAL, BillingConstants.ZONE);
		assertThat(w.from()).isEqualTo(Instant.parse("2026-02-01T05:00:00Z"));
		assertThat(w.to()).isEqualTo(Instant.parse("2026-03-01T05:00:00Z"));

		MonthWindow next = MonthWindow.containing(Instant.parse("2026-03-01T05:00:00Z"), BillingConstants.ZONE);
		assertThat(next.from()).isEqualTo(Instant.parse("2026-03-01T05:00:00Z"));
		assertThat(next.to()).isEqualTo(Instant.parse("2026-04-01T05:00:00Z"));
	}

	private LimitsEnforcer at(Instant now) {
		return new LimitsEnforcer(transactions, limits, Clock.fixed(now, ZoneOffset.UTC));
	}

	@Test
	void noLimitsRowOrNullLimitsAllowEverything() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		assertThatCode(() -> at(Instant.now()).check(m.tenant().getId(), new BigDecimal("999999.99")))
				.doesNotThrowAnyException();
		setLimits(m, null, null, null);
		assertThatCode(() -> at(Instant.now()).check(m.tenant().getId(), new BigDecimal("999999.99")))
				.doesNotThrowAnyException();
	}

	@Test
	void reportsWhichLimitWasExceeded() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		setLimits(m, "50.00", 2, "80.00");
		Instant now = Instant.parse("2026-03-15T12:00:00Z");
		seedTransaction(m, "a", "40.00", TransactionStatus.APPROVED, now.minusSeconds(60));
		LimitsEnforcer enforcer = at(now);
		Long id = m.tenant().getId();

		assertThatThrownBy(() -> enforcer.check(id, new BigDecimal("50.01"))).isInstanceOf(LimitExceededException.class)
				.hasMessageContaining("maxTransactionAmount");
		assertThatThrownBy(() -> enforcer.check(id, new BigDecimal("40.01")))
				.isInstanceOf(LimitExceededException.class).hasMessageContaining("monthlyTransactionAmountLimit");
		assertThatCode(() -> enforcer.check(id, new BigDecimal("40.00"))).doesNotThrowAnyException();

		seedTransaction(m, "b", "1.00", TransactionStatus.PENDING, now.minusSeconds(30));
		assertThatThrownBy(() -> enforcer.check(id, new BigDecimal("1.00"))).isInstanceOf(LimitExceededException.class)
				.hasMessageContaining("monthlyTransactionCountLimit");
	}

	@Test
	void transactionJustAfterLocalMidnightBelongsToTheNewMonth() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		setLimits(m, null, 1, null);
		// Created at 2026-03-01T03:30Z = Feb 28 22:30 local: counts for February only.
		seedTransaction(m, "feb", "1.00", TransactionStatus.APPROVED, LATE_FEB_LOCAL);
		Long id = m.tenant().getId();
		assertThatThrownBy(() -> at(LATE_FEB_LOCAL.plusSeconds(60)).check(id, BigDecimal.ONE))
				.isInstanceOf(LimitExceededException.class);
		// Two hours later it is March 1st local: the count restarts.
		assertThatCode(() -> at(Instant.parse("2026-03-01T05:30:00Z")).check(id, BigDecimal.ONE))
				.doesNotThrowAnyException();
	}
}
