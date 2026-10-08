package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.kodicia.billing.transactions.domain.TransactionStatus.*;

/** The status model: the enforced transition table, the in-flight/final constants and the domain transition method. */
class TransactionStatusTest {

	/** The table of the spec, written independently of the production code. */
	private static final Map<TransactionStatus, Set<TransactionStatus>> ALLOWED = new EnumMap<>(Map.of(
			PENDING, EnumSet.of(QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED, CANCELED, EXPIRED, FAILED),
			QUEUED, EnumSet.of(AWAITING_PAYMENT, FAILED, EXPIRED),
			AWAITING_PAYMENT, EnumSet.of(APPROVED, DECLINED, CANCELED, EXPIRED, FAILED),
			APPROVED, EnumSet.noneOf(TransactionStatus.class),
			DECLINED, EnumSet.noneOf(TransactionStatus.class),
			CANCELED, EnumSet.noneOf(TransactionStatus.class),
			EXPIRED, EnumSet.noneOf(TransactionStatus.class),
			FAILED, EnumSet.noneOf(TransactionStatus.class)));

	@Test
	void theModelHasExactlyTheEightDocumentedStatuses() {
		assertThat(TransactionStatus.values()).containsExactly(PENDING, QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED,
				CANCELED, EXPIRED, FAILED);
	}

	@Test
	void everyPairOfStatusesFollowsTheTransitionTable() {
		for (TransactionStatus from : TransactionStatus.values()) {
			for (TransactionStatus to : TransactionStatus.values()) {
				assertThat(from.canTransitionTo(to)).as(from + " -> " + to).isEqualTo(ALLOWED.get(from).contains(to));
			}
		}
	}

	@ParameterizedTest
	@EnumSource(value = TransactionStatus.class, names = { "APPROVED", "DECLINED", "CANCELED", "EXPIRED", "FAILED" })
	void finalStatesNeverChange(TransactionStatus status) {
		assertThat(status.isFinal()).isTrue();
		assertThat(status.isInFlight()).isFalse();
		for (TransactionStatus to : TransactionStatus.values()) {
			assertThat(status.canTransitionTo(to)).as(status + " -> " + to).isFalse();
		}
	}

	@Test
	void inFlightAndFinalAreDefinedOnceAndPartitionTheModel() {
		assertThat(TransactionStatus.IN_FLIGHT).containsExactlyInAnyOrder(PENDING, QUEUED, AWAITING_PAYMENT);
		assertThat(TransactionStatus.FINAL).containsExactlyInAnyOrder(APPROVED, DECLINED, CANCELED, EXPIRED, FAILED);
		assertThat(TransactionStatus.COUNTED_FOR_LIMITS).containsExactlyInAnyOrder(PENDING, QUEUED, AWAITING_PAYMENT,
				APPROVED);
		for (TransactionStatus s : TransactionStatus.values()) {
			assertThat(s.isInFlight()).isEqualTo(TransactionStatus.IN_FLIGHT.contains(s));
			assertThat(s.isFinal()).isEqualTo(TransactionStatus.FINAL.contains(s)).isEqualTo(!s.isInFlight());
		}
	}

	@Test
	void everyEventTypeNamesTheStatusItLeadsTo() {
		assertThat(EventType.CREATED.toStatus()).isEqualTo(PENDING);
		assertThat(EventType.LINK_QUEUED.toStatus()).isEqualTo(QUEUED);
		assertThat(EventType.LINK_CREATED.toStatus()).isEqualTo(AWAITING_PAYMENT);
		assertThat(EventType.LINK_FAILED.toStatus()).isEqualTo(FAILED);
		assertThat(EventType.APPROVED.toStatus()).isEqualTo(APPROVED);
		assertThat(EventType.DECLINED.toStatus()).isEqualTo(DECLINED);
		assertThat(EventType.CANCELED.toStatus()).isEqualTo(CANCELED);
		assertThat(EventType.EXPIRED.toStatus()).isEqualTo(EXPIRED);
		assertThat(EventType.FAILED.toStatus()).isEqualTo(FAILED);
		// T29 adds the status-neutral PROVIDER_NOTIFIED: the nine status-changing types above are unchanged.
		// T35a adds the three status-neutral refund events (REFUND_REQUESTED, REFUND_COMPLETED, REFUND_FAILED).
		assertThat(EventType.values()).hasSize(13);
		assertThat(java.util.Arrays.stream(EventType.values()).filter(EventType::changesStatus)).hasSize(9);
		assertThat(EventType.PROVIDER_NOTIFIED.toStatus()).isNull();
		for (TransactionStatus s : TransactionStatus.values()) {
			assertThat(EventType.forStatus(s).toStatus()).isEqualTo(s);
		}
	}

	// ---------------- the domain transition method ----------------

	private static Transaction pending() {
		return Transaction.create(1L, 2L, 3L, "order-1", new BigDecimal("10.00"), "d", Map.of(), Instant.now());
	}

	@Test
	void aLegalTransitionChangesTheStatusAndReturnsTheMatchingEvent() {
		Transaction t = pending();
		Optional<TransactionEvent> event = t.transitionTo(EventType.APPROVED, ReasonCode.PROVIDER_APPROVED,
				Source.WORKER, "3", "gw-1", Instant.parse("2026-02-01T10:00:00Z"));

		assertThat(t.getStatus()).isEqualTo(APPROVED);
		assertThat(t.getGatewayReference()).isEqualTo("gw-1");
		assertThat(event).isPresent();
		TransactionEvent e = event.get();
		assertThat(e.getFromStatus()).isEqualTo(PENDING);
		assertThat(e.getToStatus()).isEqualTo(APPROVED);
		assertThat(e.getEventType()).isEqualTo(EventType.APPROVED);
		assertThat(e.getReasonCode()).isEqualTo(ReasonCode.PROVIDER_APPROVED);
		assertThat(e.getSource()).isEqualTo(Source.WORKER);
		assertThat(e.getProviderStatus()).isEqualTo("3");
		assertThat(e.getOccurredAt()).isEqualTo(Instant.parse("2026-02-01T10:00:00Z"));
	}

	@Test
	void anIllegalTransitionIsRefusedAndChangesNothing() {
		Transaction t = pending();
		t.transitionTo(EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3", "first", Instant.now());
		Instant updated = t.getUpdatedAt();

		Optional<TransactionEvent> event = t.transitionTo(EventType.CANCELED, ReasonCode.PROVIDER_CANCELED,
				Source.WORKER, "2", "second", Instant.now().plusSeconds(5));

		assertThat(event).isEmpty();
		assertThat(t.getStatus()).isEqualTo(APPROVED);
		assertThat(t.getGatewayReference()).isEqualTo("first");
		assertThat(t.getUpdatedAt()).isEqualTo(updated);
	}

	@Test
	void queuedCannotJumpToAFinalProviderResult() {
		Transaction t = pending();
		assertThat(t.transitionTo(EventType.LINK_QUEUED, null, Source.SYSTEM, null, null, Instant.now())).isPresent();
		assertThat(t.transitionTo(EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3", "x",
				Instant.now())).isEmpty();
		assertThat(t.getStatus()).isEqualTo(QUEUED);
		assertThat(t.transitionTo(EventType.LINK_CREATED, null, Source.WORKER, null, null, Instant.now())).isPresent();
		assertThat(t.getStatus()).isEqualTo(AWAITING_PAYMENT);
	}

	@Test
	void theProviderStatusIsKeptOnlyWhenItIsAShortFixedCode() {
		for (String ok : new String[] { "1", "2", "3", "Approved", "CANCELED", "a_b-c.9" }) {
			Transaction t = pending();
			assertThat(t.transitionTo(EventType.APPROVED, null, Source.WORKER, ok, null, Instant.now()).orElseThrow()
					.getProviderStatus()).isEqualTo(ok);
		}
		// Free text, URLs, whitespace, over-long values never reach the history.
		for (String bad : new String[] { "https://pay.example/x", "card 4111 1111", "token=abc", "x".repeat(41), "",
				" ", "ünï" }) {
			Transaction t = pending();
			assertThat(t.transitionTo(EventType.APPROVED, null, Source.WORKER, bad, null, Instant.now()).orElseThrow()
					.getProviderStatus()).as(bad).isNull();
		}
	}

	@Test
	void theCreatedEventHasNoFromStatusAndLeadsToPending() {
		Transaction t = pending();
		TransactionEvent e = TransactionEvent.created(42L, Source.WIDGET, Instant.parse("2026-02-01T10:00:00Z"));
		assertThat(e.getTransactionId()).isEqualTo(42L);
		assertThat(e.getFromStatus()).isNull();
		assertThat(e.getToStatus()).isEqualTo(PENDING);
		assertThat(e.getEventType()).isEqualTo(EventType.CREATED);
		assertThat(e.getReasonCode()).isNull();
		assertThat(e.getSource()).isEqualTo(Source.WIDGET);
		assertThat(e.getProviderStatus()).isNull();
		assertThat(t.getStatus()).isEqualTo(PENDING);
	}

	@Test
	void theReasonCodeSetIsSmallAndDocumented() {
		assertThat(ReasonCode.values()).extracting(Enum::name).containsExactlyInAnyOrder("PROVIDER_APPROVED",
				"PROVIDER_DECLINED", "PROVIDER_CANCELED", "PROVIDER_FAILED", "LINK_TTL_ELAPSED",
				"LINK_CREATION_FAILED", "ATTEMPTS_EXHAUSTED", "PROVIDER_UNREACHABLE",
				// T35a: the fixed codes of the refund events.
				"REFUND_CUSTOMER_REQUEST", "REFUND_DUPLICATE", "REFUND_FRAUD", "REFUND_OTHER", "REFUND_PROVIDER_CONFIRMED",
				"REFUND_NOT_SUPPORTED", "REFUND_WINDOW_CLOSED", "REFUND_PROVIDER_REJECTED");
		assertThat(Source.values()).extracting(Enum::name).containsExactlyInAnyOrder("WIDGET", "WORKER",
				"PROVIDER_QUERY", "NOTIFICATION", "SYSTEM", "API");
	}
}
