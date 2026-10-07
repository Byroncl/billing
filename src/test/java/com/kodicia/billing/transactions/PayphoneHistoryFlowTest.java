package com.kodicia.billing.transactions;

import static com.kodicia.billing.transactions.EventAsserts.assertEvent;
import static com.kodicia.billing.transactions.EventAsserts.types;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.service.PaymentService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The status history of the Payphone link flow over the real stack with a fake Payphone server: the new statuses, the
 * event written by each path (type, reason, source, provider status), the webhook types and that no event ever holds a
 * secret, the payment URL or provider free text.
 */
public class PayphoneHistoryFlowTest extends PayphoneTestSupport {

	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	TransactionEventRepository events;
	@Autowired
	PaymentService payments;
	@jakarta.persistence.PersistenceContext
	jakarta.persistence.EntityManager entityManager;

	private void runVerify(Transaction t) {
		entityManager.flush();
		makeJobDue("VERIFY", t);
		worker.runOnce();
		entityManager.flush();
		entityManager.clear();
	}

	private Transaction paid(Merchant m) throws Exception {
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		entityManager.flush();
		entityManager.clear();
		Transaction t = onlyTransactionOf(m);
		entityManager.clear();
		return t;
	}

	private List<TransactionEvent> timeline(Transaction t) {
		entityManager.flush();
		return events.findByTransactionIdOrderByOccurredAtAscIdAsc(t.getId());
	}

	private String webhookType(Transaction t) {
		OutboxJob job = jobs.findByTypeAndAggregateId("WEBHOOK", t.getId()).orElseThrow();
		return (String) job.getPayload().get("type");
	}

	// ---------------- pay ----------------

	@Test
	void payWritesCreatedAndLinkCreatedAndMovesToAwaitingPayment() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.action.type").value("OPEN_URL"));
		entityManager.flush();
		Transaction t = onlyTransactionOf(m);

		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_CREATED);
		assertEvent(timeline.get(0), null, TransactionStatus.PENDING, EventType.CREATED, null, Source.WIDGET, null);
		assertEvent(timeline.get(1), TransactionStatus.PENDING, TransactionStatus.AWAITING_PAYMENT,
				EventType.LINK_CREATED, null, Source.WIDGET, null);
		assertThat(jobCount("WEBHOOK", t.getId())).as("in-flight emits nothing").isZero();
	}

	@Test
	void aLinkCreationFailureWritesLinkFailedWithTheFixedReasonFromTheWidget() throws Exception {
		Merchant m = payphoneMerchant();
		PAYPHONE.createLink = r -> Reply.status(503);
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isBadGateway());
		entityManager.flush();
		entityManager.clear();
		Transaction t = onlyTransactionOf(m);

		assertThat(statusOf(t)).isEqualTo("FAILED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_FAILED);
		assertEvent(timeline.get(1), TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.LINK_FAILED,
				ReasonCode.LINK_CREATION_FAILED, Source.WIDGET, null);
		assertThat(webhookType(t)).isEqualTo("transaction.failed");
	}

	// ---------------- VERIFY job ----------------

	@Test
	void verifyApprovalWritesOneApprovedEventWithPayphoneStatusCode3FromTheWorker() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":424242}");

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("APPROVED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_CREATED, EventType.APPROVED);
		assertEvent(timeline.get(2), TransactionStatus.AWAITING_PAYMENT, TransactionStatus.APPROVED,
				EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3");
		assertThat(webhookType(t)).isEqualTo("transaction.approved");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void verifyCancellationWritesCanceledNotDeclinedWithPayphoneStatusCode2() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionStatus\":\"Canceled\",\"transactionId\":9}");

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("CANCELED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_CREATED, EventType.CANCELED);
		assertEvent(timeline.get(2), TransactionStatus.AWAITING_PAYMENT, TransactionStatus.CANCELED,
				EventType.CANCELED, ReasonCode.PROVIDER_CANCELED, Source.WORKER, "2");
		assertThat(webhookType(t)).isEqualTo("transaction.canceled");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("DONE");
	}

	@Test
	void payphoneNeverProducesDeclinedWhateverItAnswers() throws Exception {
		for (String body : List.of("{\"statusCode\":2,\"transactionStatus\":\"Declined\"}",
				"{\"transactionStatus\":\"Rejected\"}", "{\"transactionStatus\":\"Declined\"}")) {
			Merchant m = payphoneMerchant();
			Transaction t = paid(m);
			PAYPHONE.sale = r -> Reply.ok(body);
			runVerify(t);
			assertThat(statusOf(t)).as(body).isEqualTo("CANCELED");
			assertThat(timeline(t)).extracting(TransactionEvent::getEventType).doesNotContain(EventType.DECLINED);
		}
	}

	@Test
	void keepingWaitingWritesNoEventAndKeepsTheStatus() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		for (Reply reply : List.of(Reply.ok("{\"statusCode\":1}"), Reply.status(404), Reply.ok("{\"statusCode\":9}"),
				Reply.status(503), Reply.status(401))) {
			PAYPHONE.sale = r -> reply;
			runVerify(t);
		}
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(types(timeline(t))).containsExactly(EventType.CREATED, EventType.LINK_CREATED);
		assertThat(jobCount("WEBHOOK", t.getId())).isZero();
	}

	@Test
	void afterTheLinkExpiryPlusGraceTheTransactionExpiresWithLinkTtlElapsedFromTheWorker() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.status(404);
		entityManager.flush();
		jdbc.update("update transactions set payment_expires_at = ? where id = ?",
				Timestamp.from(Instant.now().minusSeconds(121)), t.getId());

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("EXPIRED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_CREATED, EventType.EXPIRED);
		assertEvent(timeline.get(2), TransactionStatus.AWAITING_PAYMENT, TransactionStatus.EXPIRED, EventType.EXPIRED,
				ReasonCode.LINK_TTL_ELAPSED, Source.WORKER, null);
		assertThat(webhookType(t)).isEqualTo("transaction.expired");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void aTransactionThatNeverGotItsLinkFailsFromPendingAfterTheTtlWithLinkCreationFailed() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		Transaction t = payments.open(s.session().getId()).transaction();
		entityManager.flush();
		PAYPHONE.sale = r -> Reply.status(404);
		jdbc.update("update transactions set created_at = ? where id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofHours(1)).minusSeconds(130)), t.getId());
		entityManager.clear();

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("FAILED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_FAILED);
		assertEvent(timeline.get(1), TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.LINK_FAILED,
				ReasonCode.LINK_CREATION_FAILED, Source.WORKER, null);
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(webhookType(t)).isEqualTo("transaction.failed");
		// A second pass finds it settled: still one event more than creation and one webhook.
		runVerify(t);
		assertThat(timeline(t)).hasSize(2);
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void theOutboxDeadlineSafetyNetFailsAPendingTransactionThatNeverGotItsLinkFromTheSystem() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		Transaction t = payments.open(s.session().getId()).transaction();
		entityManager.flush();
		PAYPHONE.sale = r -> Reply.status(404);
		jdbc.update("update outbox_jobs set deadline_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), t.getId());
		entityManager.clear();

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("FAILED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_FAILED);
		assertEvent(timeline.get(1), TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.LINK_FAILED,
				ReasonCode.LINK_CREATION_FAILED, Source.SYSTEM, null);
		assertThat(webhookType(t)).isEqualTo("transaction.failed");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void theOutboxDeadlineSafetyNetExpiresFromTheSystem() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.status(404);
		entityManager.flush();
		jdbc.update("update outbox_jobs set deadline_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), t.getId());

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("EXPIRED");
		List<TransactionEvent> timeline = timeline(t);
		assertThat(timeline).hasSize(3);
		assertEvent(timeline.get(2), TransactionStatus.AWAITING_PAYMENT, TransactionStatus.EXPIRED, EventType.EXPIRED,
				ReasonCode.LINK_TTL_ELAPSED, Source.SYSTEM, null);
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	// ---------------- on-demand check from the result endpoint ----------------

	@Test
	void anOnDemandApprovalWritesApprovedWithSourceProviderQuery() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionId\":77}");

		result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("APPROVED"))
				.andExpect(jsonPath("$.action").doesNotExist());
		entityManager.flush();
		Transaction t = onlyTransactionOf(m);

		List<TransactionEvent> timeline = timeline(t);
		assertThat(types(timeline)).containsExactly(EventType.CREATED, EventType.LINK_CREATED, EventType.APPROVED);
		assertEvent(timeline.get(2), TransactionStatus.AWAITING_PAYMENT, TransactionStatus.APPROVED,
				EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.PROVIDER_QUERY, "3");
		assertThat(webhookType(t)).isEqualTo("transaction.approved");
		// The VERIFY job then finds the transaction settled: no second event, no second webhook.
		runVerify(t);
		assertThat(timeline(t)).hasSize(3);
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void anOnDemandCancellationWritesCanceledAndTheResultSaysSo() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionId\":78}");

		result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("CANCELED"))
				.andExpect(jsonPath("$.action").doesNotExist());
		entityManager.flush();
		Transaction t = onlyTransactionOf(m);

		List<TransactionEvent> timeline = timeline(t);
		assertEvent(timeline.get(timeline.size() - 1), TransactionStatus.AWAITING_PAYMENT, TransactionStatus.CANCELED,
				EventType.CANCELED, ReasonCode.PROVIDER_CANCELED, Source.PROVIDER_QUERY, "2");
		assertThat(webhookType(t)).isEqualTo("transaction.canceled");
	}

	@Test
	void theResultOfALiveLinkReportsAwaitingPaymentWithItsAction() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());

		result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("AWAITING_PAYMENT"))
				.andExpect(jsonPath("$.action.type").value("OPEN_URL"));
	}

	// ---------------- merchant API: every status is filterable ----------------

	@Test
	void theMerchantListFilterAcceptsEveryStatus() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionId\":1}");
		runVerify(t);

		for (TransactionStatus filter : TransactionStatus.values()) {
			var request = get(TRANSACTIONS).param("status", filter.name()).header(KEY_HEADER, m.apiKey());
			mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.content.length()")
					.value(filter == TransactionStatus.CANCELED ? 1 : 0));
		}
		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
	}

	// ---------------- no secret anywhere in the history ----------------

	@Test
	void noEventEverHoldsATokenAStoreIdAUrlOrProviderText() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionStatus\":\"Canceled " + TOKEN
				+ " https://evil.example\",\"transactionId\":\"" + STORE + "\"}");
		runVerify(t);
		Merchant failing = payphoneMerchant();
		PAYPHONE.createLink = r -> Reply.status(400);
		pay(seedOpenSession(failing, "5.00").token()).andExpect(status().isBadGateway());
		entityManager.flush();

		List<String> rows = jdbc.queryForList("select coalesce(from_status, '') || '|' || to_status || '|' || event_type "
				+ "|| '|' || coalesce(reason_code, '') || '|' || source || '|' || coalesce(provider_status, '') "
				+ "|| '|' || cast(occurred_at as varchar) from transaction_events", String.class);
		assertThat(rows).hasSizeGreaterThanOrEqualTo(5);
		String all = String.join("\n", rows);
		for (String forbidden : List.of(TOKEN, STORE, "http", "payp.page.link", "evil", "Canceled", "Bearer")) {
			assertThat(all).as(forbidden).doesNotContain(forbidden);
		}
		assertThat(capturedLogs()).doesNotContain(TOKEN).doesNotContain(STORE);
	}

}
