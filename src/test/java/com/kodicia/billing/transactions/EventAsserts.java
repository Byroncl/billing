package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.List;

/** Assertion helpers shared by the transaction-history tests. */
final class EventAsserts {

	private EventAsserts() {
	}

	/** Asserts every column of one event ({@code from} and {@code reason} may be null; so may {@code providerStatus}). */
	static void assertEvent(TransactionEvent e, TransactionStatus from, TransactionStatus to, EventType type,
			ReasonCode reason, Source source, String providerStatus) {
		assertThat(e.getFromStatus()).as("from").isEqualTo(from);
		assertThat(e.getToStatus()).as("to").isEqualTo(to);
		assertThat(e.getEventType()).as("type").isEqualTo(type);
		assertThat(e.getReasonCode()).as("reason").isEqualTo(reason);
		assertThat(e.getSource()).as("source").isEqualTo(source);
		assertThat(e.getProviderStatus()).as("provider status").isEqualTo(providerStatus);
		assertThat(e.getOccurredAt()).isNotNull();
	}

	/** The event types of a timeline, in order. */
	static List<EventType> types(List<TransactionEvent> events) {
		return events.stream().map(TransactionEvent::getEventType).toList();
	}
}
