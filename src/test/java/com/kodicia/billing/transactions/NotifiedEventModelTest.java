package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The status-neutral history event of T29 ({@code PROVIDER_NOTIFIED}): it records that the provider said something without
 * changing the status, so it is not a transition: the transition table stays as it was and the domain method never turns it
 * into a status change.
 */
class NotifiedEventModelTest {

	private static final Instant NOW = Instant.parse("2026-10-07T10:00:00Z");

	private static Transaction awaiting() {
		Transaction t = Transaction.create(1L, 2L, 3L, "order", new BigDecimal("10.00"), null, Map.of(), NOW);
		t.transitionTo(EventType.LINK_CREATED, null, Source.WIDGET, null, null, NOW);
		return t;
	}

	@Test
	void theTypeLeadsToNoStatus() {
		assertThat(EventType.PROVIDER_NOTIFIED.toStatus()).isNull();
		assertThat(EventType.PROVIDER_NOTIFIED.changesStatus()).isFalse();
		for (EventType type : EventType.values()) {
			// The refund events (T35a) are status-neutral too: a refund never changes the transaction status.
			if (type != EventType.PROVIDER_NOTIFIED && !type.isRefund()) {
				assertThat(type.changesStatus()).as(type.name()).isTrue();
				assertThat(type.toStatus()).as(type.name()).isNotNull();
			}
		}
	}

	@Test
	void theDomainTransitionRefusesItAndChangesNothing() {
		for (TransactionStatus from : TransactionStatus.values()) {
			Transaction t = Transaction.create(1L, 2L, 3L, "order", new BigDecimal("10.00"), null, Map.of(), NOW);
			if (from != TransactionStatus.PENDING) {
				t.transitionTo(EventType.forStatus(from), null, Source.SYSTEM, null, null, NOW);
			}
			Instant before = t.getUpdatedAt();

			var event = t.transitionTo(EventType.PROVIDER_NOTIFIED, null, Source.NOTIFICATION, "3", "ref", NOW.plusSeconds(5));

			assertThat(event).as("from " + from).isEmpty();
			assertThat(t.getStatus()).isEqualTo(from);
			assertThat(t.getGatewayReference()).isNull();
			assertThat(t.getUpdatedAt()).isEqualTo(before);
		}
	}

	@Test
	void theNotifiedEventStaysInTheCurrentStatusAndKeepsOnlyTheFixedCode() {
		TransactionEvent e = TransactionEvent.notified(7L, TransactionStatus.AWAITING_PAYMENT, Source.NOTIFICATION, "3", NOW);

		assertThat(e.getEventType()).isEqualTo(EventType.PROVIDER_NOTIFIED);
		assertThat(e.getFromStatus()).isEqualTo(TransactionStatus.AWAITING_PAYMENT);
		assertThat(e.getToStatus()).isEqualTo(TransactionStatus.AWAITING_PAYMENT);
		assertThat(e.getReasonCode()).isNull();
		assertThat(e.getSource()).isEqualTo(Source.NOTIFICATION);
		assertThat(e.getProviderStatus()).isEqualTo("3");
		assertThat(e.getTransactionId()).isEqualTo(7L);
		assertThat(e.getOccurredAt()).isEqualTo(NOW);
	}

	@Test
	void aProviderStatusThatIsNotAShortCodeIsDropped() {
		for (String free : new String[] { "buyer@example.test", "Approved by bank 4111", "x".repeat(41), "", " ", "a b" }) {
			assertThat(TransactionEvent.notified(7L, TransactionStatus.AWAITING_PAYMENT, Source.NOTIFICATION, free, NOW)
					.getProviderStatus()).as("[" + free + "]").isNull();
		}
		assertThat(TransactionEvent.notified(7L, TransactionStatus.AWAITING_PAYMENT, Source.NOTIFICATION, null, NOW)
				.getProviderStatus()).isNull();
	}

	@Test
	void theTransitionTableIsUntouched() {
		Transaction t = awaiting();

		assertThat(TransactionStatus.AWAITING_PAYMENT.canTransitionTo(TransactionStatus.AWAITING_PAYMENT)).isFalse();
		assertThat(TransactionStatus.PENDING.canTransitionTo(TransactionStatus.PENDING)).isFalse();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.AWAITING_PAYMENT);
	}
}
