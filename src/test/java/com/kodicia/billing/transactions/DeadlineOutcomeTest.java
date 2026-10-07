package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.DeadlineOutcome;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The single decision of what a deadline does to an in-flight link transaction (no database). */
class DeadlineOutcomeTest {

	@Test
	void aLinkThatWasNeverCreatedIsATechnicalFailure() {
		DeadlineOutcome outcome = DeadlineOutcome.forLink(false);

		assertThat(outcome.eventType()).isEqualTo(EventType.LINK_FAILED);
		assertThat(outcome.reasonCode()).isEqualTo(ReasonCode.LINK_CREATION_FAILED);
		assertThat(outcome.finalStatus()).isEqualTo(TransactionStatus.FAILED);
	}

	@Test
	void aCreatedButUnpaidLinkExpires() {
		DeadlineOutcome outcome = DeadlineOutcome.forLink(true);

		assertThat(outcome.eventType()).isEqualTo(EventType.EXPIRED);
		assertThat(outcome.reasonCode()).isEqualTo(ReasonCode.LINK_TTL_ELAPSED);
		assertThat(outcome.finalStatus()).isEqualTo(TransactionStatus.EXPIRED);
	}

	@Test
	void theOutcomeIsDecidedFromTheTransactionsOwnLinkState() {
		Instant now = Instant.parse("2026-02-10T15:00:00Z");
		Transaction t = Transaction.create(1L, 1L, 1L, "ext", new BigDecimal("1.00"), "d", Map.of(), now);
		assertThat(DeadlineOutcome.of(t)).as("PENDING without a link").isEqualTo(DeadlineOutcome.forLink(false));

		t.recordLink("https://pay.example/x", now.plusSeconds(60));
		t.transitionTo(EventType.LINK_CREATED, null, com.kodicia.billing.transactions.domain.Source.WIDGET, null, null,
				now);
		assertThat(DeadlineOutcome.of(t)).as("AWAITING_PAYMENT with its link").isEqualTo(DeadlineOutcome.forLink(true));
	}
}
