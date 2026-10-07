package com.kodicia.billing.transactions;

import static com.kodicia.billing.transactions.EventAsserts.assertEvent;
import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.service.ChargeJobHandler;
import com.kodicia.billing.transactions.service.PaymentService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Every status change goes through the recorder and writes exactly one event with the right type, reason and source. */
public class TransactionHistoryTest extends TransactionsTestSupport {

	@Autowired
	PaymentService payments;
	@Autowired
	ChargeJobHandler chargeHandler;
	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	TransactionEventRepository events;
	@Autowired
	OutboxJobRepository jobs;

	@BeforeEach
	void reset() {
		adapter.reset();
	}

	private Transaction pending(Merchant m) {
		return seedTransaction(m, "ext-1", "15.00", TransactionStatus.PENDING, Instant.now());
	}

	private Transaction seeded(Merchant m, TransactionStatus status) {
		return seedTransaction(m, "ext-s", "15.00", status, Instant.now());
	}

	private List<TransactionEvent> timeline(Transaction t) {
		return events.findByTransactionIdOrderByOccurredAtAscIdAsc(t.getId());
	}

	private OutboxJob chargeJob(Transaction t) {
		return OutboxJob.create(ChargeJobHandler.TYPE, t.getId(), null, 8, Instant.now());
	}

	private long webhookJobs(Transaction t) {
		return jobs.findAll().stream().filter(j -> j.getType().equals("WEBHOOK") && j.getAggregateId().equals(t.getId()))
				.count();
	}

	// ---------------- creation ----------------

	@Test
	void everyTransactionCreatedByPayingGetsItsCreatedEvent() {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		Transaction t = payments.open(s.session().getId()).transaction();

		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), null, TransactionStatus.PENDING, EventType.CREATED, null, Source.WIDGET, null);
		assertThat(timeline.get(0).getTransactionId()).isEqualTo(t.getId());
		assertThat(timeline.get(0).getId()).isNotNull();
	}

	// ---------------- charge job (SERVER_CHARGE) ----------------

	@Test
	void chargeApproveWritesOneApprovedEvent() {
		Transaction t = pending(merchantWithAdapter());
		adapter.behaviour = r -> ChargeResult.approved("gw-1");

		assertThat(chargeHandler.handle(chargeJob(t)).kind()).isEqualTo(JobOutcome.Kind.DONE);

		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.APPROVED, EventType.APPROVED,
				ReasonCode.PROVIDER_APPROVED, Source.WORKER, null);
	}

	@Test
	void chargeDeclineWritesOneDeclinedEvent() {
		Transaction t = pending(merchantWithAdapter());
		adapter.behaviour = r -> ChargeResult.declined("d-1");
		chargeHandler.handle(chargeJob(t));

		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.DECLINED, EventType.DECLINED,
				ReasonCode.PROVIDER_DECLINED, Source.WORKER, null);
	}

	@Test
	void chargeFailWritesOneFailedEvent() {
		Transaction t = pending(merchantWithAdapter());
		adapter.behaviour = r -> ChargeResult.failed(null);
		chargeHandler.handle(chargeJob(t));

		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.FAILED,
				ReasonCode.PROVIDER_FAILED, Source.WORKER, null);
	}

	@Test
	void aServerChargeAdapterMayReportCanceledThroughTheSharedOutcome() {
		Transaction t = pending(merchantWithAdapter());
		adapter.behaviour = r -> ChargeResult.canceled("c-1");
		chargeHandler.handle(chargeJob(t));

		assertThat(t.getStatus()).isEqualTo(TransactionStatus.CANCELED);
		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.CANCELED, EventType.CANCELED,
				ReasonCode.PROVIDER_CANCELED, Source.WORKER, null);
		assertThat(webhookJobs(t)).isEqualTo(1);
	}

	@Test
	void exhaustedChargeAttemptsFailWithAttemptsExhaustedFromTheSystem() {
		Transaction t = pending(merchantWithAdapter());
		chargeHandler.onExhausted(chargeJob(t));

		assertThat(t.getStatus()).isEqualTo(TransactionStatus.FAILED);
		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.FAILED,
				ReasonCode.ATTEMPTS_EXHAUSTED, Source.SYSTEM, null);
		// Exhausting again (a re-delivered hook) is an idempotent no-op.
		chargeHandler.onExhausted(chargeJob(t));
		assertThat(timeline(t)).hasSize(1);
		assertThat(webhookJobs(t)).isEqualTo(1);
	}

	// ---------------- link flow ----------------

	@Test
	void aCreatedLinkMovesToAwaitingPaymentWithALinkCreatedEvent() {
		Transaction t = pending(merchantWithAdapter());

		assertThat(payments.recordLink(t.getId(), "https://pay.example/abc", Instant.now().plusSeconds(3600))).isTrue();

		assertThat(transactions.findById(t.getId()).orElseThrow().getStatus())
				.isEqualTo(TransactionStatus.AWAITING_PAYMENT);
		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.AWAITING_PAYMENT,
				EventType.LINK_CREATED, null, Source.WIDGET, null);
		assertThat(webhookJobs(t)).as("in-flight states emit nothing").isZero();
	}

	@Test
	void aLinkIsNeverRecordedOnAFinalOrAlreadyLinkedTransaction() {
		Merchant m = merchantWithAdapter();
		Transaction approved = seeded(m, TransactionStatus.APPROVED);
		assertThat(payments.recordLink(approved.getId(), "https://pay.example/late", Instant.now().plusSeconds(60)))
				.isFalse();
		assertThat(transactions.findById(approved.getId()).orElseThrow().getPaymentUrl()).isNull();
		assertThat(timeline(approved)).isEmpty();

		Transaction t = pending(m);
		assertThat(payments.recordLink(t.getId(), "https://pay.example/1", Instant.now().plusSeconds(60))).isTrue();
		assertThat(payments.recordLink(t.getId(), "https://pay.example/2", Instant.now().plusSeconds(60))).isFalse();
		assertThat(transactions.findById(t.getId()).orElseThrow().getPaymentUrl()).isEqualTo("https://pay.example/1");
		assertThat(timeline(t)).hasSize(1);
	}

	@Test
	void aLinkCreationFailureFailsWithLinkFailedFromTheWidgetAndQueuesTheWebhookOnce() {
		Transaction t = pending(merchantWithAdapter());

		assertThat(payments.failInitiation(t.getId())).isTrue();
		assertThat(payments.failInitiation(t.getId())).as("idempotent").isFalse();

		assertThat(t.getStatus()).isEqualTo(TransactionStatus.FAILED);
		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.LINK_FAILED,
				ReasonCode.LINK_CREATION_FAILED, Source.WIDGET, null);
		assertThat(webhookJobs(t)).isEqualTo(1);
	}

	@Test
	void atTheDeadlineAPendingTransactionFailsAndAnAwaitingPaymentOneExpiresEachWithOneEventAndTheGivenSource() {
		Merchant m = merchantWithAdapter();
		Transaction fromPending = pending(m);
		Transaction fromAwaiting = seeded(m, TransactionStatus.AWAITING_PAYMENT);

		assertThat(payments.expireIfInFlight(fromPending.getId(), Source.WORKER)).isTrue();
		assertThat(payments.expireIfInFlight(fromAwaiting.getId(), Source.SYSTEM)).isTrue();
		assertThat(payments.expireIfInFlight(fromAwaiting.getId(), Source.SYSTEM)).isFalse();

		assertThat(timeline(fromPending)).singleElement().satisfies(e -> assertEvent(e, TransactionStatus.PENDING,
				TransactionStatus.FAILED, EventType.LINK_FAILED, ReasonCode.LINK_CREATION_FAILED, Source.WORKER, null));
		assertThat(timeline(fromAwaiting)).singleElement().satisfies(
				e -> assertEvent(e, TransactionStatus.AWAITING_PAYMENT, TransactionStatus.EXPIRED, EventType.EXPIRED,
						ReasonCode.LINK_TTL_ELAPSED, Source.SYSTEM, null));
		assertThat(webhookJobs(fromPending)).isEqualTo(1);
		assertThat(webhookJobs(fromAwaiting)).isEqualTo(1);
	}

	// ---------------- guarded apply: refusals write nothing ----------------

	@Test
	void aFinalTransactionIsImmutableAndRefusedResultsWriteNothing() {
		Transaction t = pending(merchantWithAdapter());
		assertThat(payments.applyResult(t.getId(), ChargeResult.approved("a-1"))).isTrue();

		assertThat(payments.applyResult(t.getId(), ChargeResult.declined("d-1"))).isFalse();
		assertThat(payments.applyResult(t.getId(), ChargeResult.canceled("c-1"))).isFalse();
		assertThat(payments.applyResult(t.getId(), ChargeResult.failed(null))).isFalse();
		assertThat(payments.applyResult(t.getId(), ChargeResult.approved("a-2"))).as("same result again").isFalse();
		assertThat(payments.failIfPending(t.getId())).isFalse();
		assertThat(payments.expireIfInFlight(t.getId(), Source.WORKER)).isFalse();
		assertThat(payments.failInitiation(t.getId())).isFalse();

		Transaction reloaded = transactions.findById(t.getId()).orElseThrow();
		assertThat(reloaded.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(reloaded.getGatewayReference()).isEqualTo("a-1");
		assertThat(timeline(t)).hasSize(1);
		assertThat(webhookJobs(t)).isEqualTo(1);
	}

	@Test
	void aQueuedTransactionRefusesAProviderResultBecauseTheTableDoesNotAllowIt() {
		Transaction t = seeded(merchantWithAdapter(), TransactionStatus.QUEUED);

		assertThat(payments.applyResult(t.getId(), ChargeResult.approved("a-1"))).isFalse();
		assertThat(payments.applyResult(t.getId(), ChargeResult.declined("d-1"))).isFalse();

		assertThat(transactions.findById(t.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.QUEUED);
		assertThat(timeline(t)).isEmpty();
		assertThat(webhookJobs(t)).isZero();
		// QUEUED may still fail at the deadline (its link was never created), and the history shows where it came from.
		assertThat(payments.expireIfInFlight(t.getId(), Source.SYSTEM)).isTrue();
		assertThat(timeline(t)).singleElement().satisfies(e -> assertEvent(e, TransactionStatus.QUEUED,
				TransactionStatus.FAILED, EventType.LINK_FAILED, ReasonCode.LINK_CREATION_FAILED, Source.SYSTEM, null));
	}

	@Test
	void anAwaitingPaymentTransactionAcceptsEveryProviderResult() {
		Merchant m = merchantWithAdapter();
		for (ChargeResult result : List.of(ChargeResult.approved("a"), ChargeResult.declined("d"),
				ChargeResult.canceled("c"), ChargeResult.failed(null))) {
			Transaction t = seeded(m, TransactionStatus.AWAITING_PAYMENT);
			assertThat(payments.applyResult(t.getId(), result)).as(result.outcome().name()).isTrue();
			assertThat(timeline(t)).singleElement().satisfies(
					e -> assertThat(e.getFromStatus()).isEqualTo(TransactionStatus.AWAITING_PAYMENT));
			assertThat(webhookJobs(t)).isEqualTo(1);
		}
	}

	// ---------------- what an event may contain ----------------

	@Test
	void theProviderStatusIsStoredOnlyAsAShortFixedCode() {
		Merchant m = merchantWithAdapter();
		Transaction ok = pending(m);
		Transaction free = pending(m);

		payments.applyResult(ok.getId(), ChargeResult.approved("ref", "3"), Source.PROVIDER_QUERY);
		payments.applyResult(free.getId(), ChargeResult.approved("ref", "token=SECRET http://x card 4111"),
				Source.PROVIDER_QUERY);

		assertThat(timeline(ok)).singleElement().satisfies(e -> {
			assertThat(e.getProviderStatus()).isEqualTo("3");
			assertThat(e.getSource()).isEqualTo(Source.PROVIDER_QUERY);
		});
		assertThat(timeline(free)).singleElement().satisfies(e -> assertThat(e.getProviderStatus()).isNull());
	}

	@Test
	void theEventsTableNeverHoldsTheGatewayReferenceCredentialsOrUrls() {
		Merchant m = merchantWithAdapter();
		Transaction t = pending(m);
		payments.recordLink(t.getId(), "https://pay.example/secret-link-token", Instant.now().plusSeconds(60));
		payments.applyResult(t.getId(), ChargeResult.approved("gw-secret-ref-123", "3"));

		List<String> rows = jdbc.queryForList("select coalesce(from_status, '') || '|' || to_status || '|' || event_type "
				+ "|| '|' || coalesce(reason_code, '') || '|' || source || '|' || coalesce(provider_status, '') "
				+ "from transaction_events where transaction_id = ?", String.class, t.getId());
		assertThat(rows).hasSize(2);
		String all = String.join("\n", rows);
		assertThat(all).doesNotContain("gw-secret").doesNotContain("secret-link-token").doesNotContain("http")
				.doesNotContain("pay.example").doesNotContain("15.00").doesNotContain("ext-1");
		// The table has no free-text column at all: only enum codes and the short provider status.
		assertThat(jdbc.queryForList("select column_name from information_schema.columns "
				+ "where table_name = 'transaction_events' order by ordinal_position", String.class))
				.containsExactly("id", "transaction_id", "from_status", "to_status", "event_type", "reason_code",
						"source", "provider_status", "occurred_at");
	}

	// ---------------- the timeline read method ----------------

	@Test
	void theTimelineIsOrderedByOccurredAtThenIdAndScopedToTheTransaction() {
		Merchant m = merchantWithAdapter();
		Transaction t = pending(m);
		Transaction other = pending(m);
		Instant t0 = Instant.parse("2026-02-01T10:00:00Z");
		events.save(TransactionEvent.record(t.getId(), TransactionStatus.AWAITING_PAYMENT, EventType.APPROVED,
				ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3", t0.plusSeconds(10)));
		events.save(TransactionEvent.created(t.getId(), Source.WIDGET, t0));
		events.save(TransactionEvent.record(t.getId(), TransactionStatus.PENDING, EventType.LINK_CREATED, null,
				Source.WIDGET, null, t0.plusSeconds(10)));
		events.save(TransactionEvent.created(other.getId(), Source.WIDGET, t0));

		List<TransactionEvent> timeline = timeline(t);

		assertThat(timeline).extracting(TransactionEvent::getEventType).containsExactly(EventType.CREATED,
				EventType.APPROVED, EventType.LINK_CREATED);
		assertThat(timeline).extracting(TransactionEvent::getTransactionId).containsOnly(t.getId());
		assertThat(timeline(other)).hasSize(1);
		assertThat(events.findByTransactionIdOrderByOccurredAtAscIdAsc(-1L)).isEmpty();
	}
}
