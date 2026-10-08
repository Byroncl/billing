package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The refund model without Spring: the refund life, the transaction's refunded amount and the status-neutral refund events. */
class RefundDomainTest {

	private static final Instant NOW = Instant.parse("2026-03-10T15:00:00Z");

	private static Refund refund() {
		return Refund.request(1L, 2L, new BigDecimal("10"), RefundReason.CUSTOMER_REQUEST, RequesterKind.API_KEY, 3L, null,
				null, NOW);
	}

	private static Transaction approved(String amount) {
		Transaction t = Transaction.create(1L, 1L, 1L, "order", new BigDecimal(amount), null, Map.of(), NOW);
		t.transitionTo(EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER, null, "ref", NOW);
		return t;
	}

	// ---- the refund life ----

	@Test
	void aRefundStartsRequestedAtScaleTwoAndMovesForwardOnly() {
		Refund r = refund();
		assertThat(r.getStatus()).isEqualTo(RefundStatus.REQUESTED);
		assertThat(r.getAmount().toPlainString()).isEqualTo("10.00");
		assertThat(r.getFailureCode()).isNull();

		assertThat(r.markProcessing(NOW)).isTrue();
		assertThat(r.markProcessing(NOW)).as("already processing: nothing changes").isFalse();
		assertThat(r.getStatus()).isEqualTo(RefundStatus.PROCESSING);

		assertThat(r.complete(NOW)).isTrue();
		assertThat(r.getStatus()).isEqualTo(RefundStatus.COMPLETED);
		assertThat(r.complete(NOW)).isFalse();
		assertThat(r.fail(RefundFailureCode.PROVIDER_REJECTED, NOW)).isFalse();
		assertThat(r.markProcessing(NOW)).isFalse();
		assertThat(r.getStatus()).isEqualTo(RefundStatus.COMPLETED);
		assertThat(r.getFailureCode()).isNull();
	}

	@Test
	void aRefundCanFailStraightFromRequestedAndThenNeverChanges() {
		Refund r = refund();

		assertThat(r.fail(RefundFailureCode.WINDOW_CLOSED, NOW)).isTrue();

		assertThat(r.getStatus()).isEqualTo(RefundStatus.FAILED);
		assertThat(r.getFailureCode()).isEqualTo(RefundFailureCode.WINDOW_CLOSED);
		assertThat(r.complete(NOW)).isFalse();
		assertThat(r.fail(RefundFailureCode.NOT_SUPPORTED, NOW)).isFalse();
		assertThat(r.getFailureCode()).isEqualTo(RefundFailureCode.WINDOW_CLOSED);
	}

	@Test
	void theIdempotencyKeyAndItsHashGoTogether() {
		assertThatThrownBy(() -> Refund.request(1L, 2L, BigDecimal.ONE, RefundReason.OTHER, RequesterKind.API_KEY, 3L, "k",
				null, NOW)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> Refund.request(1L, 2L, BigDecimal.ONE, RefundReason.OTHER, RequesterKind.API_KEY, 3L, null,
				"h", NOW)).isInstanceOf(IllegalArgumentException.class);
		assertThat(refund().toString()).doesNotContain("idempotency");
	}

	@Test
	void everyFailureCodeAndReasonMapsToAFixedEventReason() {
		for (RefundFailureCode code : RefundFailureCode.values()) {
			assertThat(code.eventReason()).as(code.name()).isNotNull();
		}
		for (RefundReason reason : RefundReason.values()) {
			assertThat(reason.eventReason().name()).isEqualTo("REFUND_" + reason.name());
		}
	}

	// ---- the transaction's refunded amount ----

	@Test
	void aNewTransactionHasRefundedNothing() {
		assertThat(approved("25.00").getRefundedAmount().toPlainString()).isEqualTo("0.00");
	}

	@Test
	void refundsAddUpAndNeverPassTheAmountAndTheStatusStaysApproved() {
		Transaction t = approved("25.00");

		t.addRefunded(new BigDecimal("10.00"), NOW);
		t.addRefunded(new BigDecimal("15"), NOW);

		assertThat(t.getRefundedAmount().toPlainString()).isEqualTo("25.00");
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThatThrownBy(() -> t.addRefunded(new BigDecimal("0.01"), NOW)).isInstanceOf(IllegalStateException.class);
		assertThat(t.getRefundedAmount().toPlainString()).isEqualTo("25.00");
	}

	@Test
	void aRefundCanOnlyBeCountedOnAnApprovedTransactionWithAValidAmount() {
		Transaction pending = Transaction.create(1L, 1L, 1L, "order", new BigDecimal("25.00"), null, Map.of(), NOW);
		assertThatThrownBy(() -> pending.addRefunded(BigDecimal.ONE, NOW)).isInstanceOf(IllegalStateException.class);

		Transaction t = approved("25.00");
		assertThatThrownBy(() -> t.addRefunded(BigDecimal.ZERO, NOW)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> t.addRefunded(new BigDecimal("-1.00"), NOW)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> t.addRefunded(new BigDecimal("1.001"), NOW)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> t.addRefunded(null, NOW)).isInstanceOf(IllegalStateException.class);
		assertThat(t.getRefundedAmount().toPlainString()).isEqualTo("0.00");
	}

	// ---- the refund events are status-neutral ----

	@Test
	void refundEventsAreStatusNeutralAndNeverTransitionAnything() {
		for (EventType type : new EventType[] { EventType.REFUND_REQUESTED, EventType.REFUND_COMPLETED,
				EventType.REFUND_FAILED }) {
			assertThat(type.isRefund()).isTrue();
			assertThat(type.changesStatus()).isFalse();
			assertThat(type.toStatus()).isNull();
			Transaction t = approved("25.00");
			assertThat(t.transitionTo(type, null, Source.API, null, null, NOW)).as(type.name()).isEmpty();
			assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		}
		assertThat(EventType.APPROVED.isRefund()).isFalse();
		assertThat(EventType.PROVIDER_NOTIFIED.isRefund()).isFalse();
	}

	@Test
	void aRefundEventCarriesTheTransactionStatusAsFromAndToAndOnlyAFixedReason() {
		TransactionEvent e = TransactionEvent.refund(7L, TransactionStatus.APPROVED, EventType.REFUND_REQUESTED,
				ReasonCode.REFUND_FRAUD, Source.API, NOW);

		assertThat(e.getFromStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(e.getToStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(e.getEventType()).isEqualTo(EventType.REFUND_REQUESTED);
		assertThat(e.getReasonCode()).isEqualTo(ReasonCode.REFUND_FRAUD);
		assertThat(e.getSource()).isEqualTo(Source.API);
		assertThat(e.getProviderStatus()).isNull();
		assertThatThrownBy(() -> TransactionEvent.refund(7L, TransactionStatus.APPROVED, EventType.APPROVED, null, Source.API,
				NOW)).isInstanceOf(IllegalArgumentException.class);
	}
}
