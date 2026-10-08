package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.service.PendingTransactionReconciler;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Payphone payment-link flow over the real stack with a fake Payphone server (rolled back per test). The status-query budget is
 * switched off here ({@code status-per-minute=0}, unlimited): several tests run many checks of one gateway within milliseconds of the
 * real clock to look at the VERIFY schedule or the failure handling, which is a different subject from the budget (that has its own
 * tests: {@link StatusBudgetTest}).
 */
@TestPropertySource(properties = "kodicia.gateways.payphone.status-per-minute=0")
public class PayphoneFlowTest extends PayphoneTestSupport {

	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	PaymentService payments;
	@Autowired
	PendingTransactionReconciler reconciler;
	@jakarta.persistence.PersistenceContext
	jakarta.persistence.EntityManager entityManager;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode body(ResultActions r) throws Exception {
		return json.readTree(r.andReturn().getResponse().getContentAsString());
	}

	private Instant instantOf(String sql, Object... args) {
		entityManager.flush();
		Timestamp ts = jdbc.queryForObject(sql, Timestamp.class, args);
		return ts == null ? null : ts.toInstant();
	}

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
		// Detached: later out-of-band SQL updates must be visible to the handlers, not hidden by a stale entity.
		entityManager.clear();
		return t;
	}

	// ---- pay: happy path ----

	@Test
	void payCreatesTheLinkAfterCommitAndAnswersOpenUrlAction() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		Instant before = Instant.now();

		ResultActions r = pay(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.action.type").value("OPEN_URL"))
				.andExpect(jsonPath("$.action.url").value("https://payp.page.link/aYu55"));
		JsonNode b = body(r);
		Transaction t = onlyTransactionOf(m);
		assertThat(b.get("transactionPublicId").asString()).isEqualTo(t.getPublicId().toString());
		assertThat(b.get("action").propertyNames()).containsExactlyInAnyOrder("type", "url", "expiresAt");
		Instant expires = Instant.parse(b.get("action").get("expiresAt").asString());
		assertThat(expires).isBetween(before.plus(Duration.ofMinutes(59)), Instant.now().plus(Duration.ofMinutes(61)));

		entityManager.flush();
		Map<String, Object> row = jdbc.queryForMap(
				"select gateway_client_ref, payment_url, payment_expires_at from transactions where id = ?", t.getId());
		assertThat((String) row.get("gateway_client_ref")).hasSize(14).matches("[A-Z2-7]{14}");
		assertThat(row.get("payment_url")).isEqualTo("https://payp.page.link/aYu55");
		assertThat(row.get("payment_expires_at")).isNotNull();

		assertThat(PAYPHONE.linkRequests()).hasSize(1);
		JsonNode sent = json.readTree(PAYPHONE.linkRequests().get(0).body());
		assertThat(sent.get("clientTransactionId").asString()).isEqualTo(row.get("gateway_client_ref"));
		assertThat(sent.get("amount").asLong()).isEqualTo(1005);
		assertThat(sent.get("additionalData").asString()).isEqualTo("txn:" + t.getPublicId());
		assertThat(sent.get("reference").asString()).isEqualTo("A description");
		assertThat(PAYPHONE.linkRequests().get(0).body()).doesNotContain("pro").doesNotContain("order-1");
		assertThat(body(r).toString()).doesNotContain(TOKEN).doesNotContain(STORE);
	}

	@Test
	void payQueuesAVerifyJobAndNoChargeJob() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);

		assertThat(jobCount("CHARGE", t.getId())).isZero();
		assertThat(jobCount("VERIFY", t.getId())).isEqualTo(1);
		OutboxJob job = jobs.findByTypeAndAggregateId("VERIFY", t.getId()).orElseThrow();
		assertThat(job.getPayload()).isNull();
		assertThat(Duration.between(Instant.now(), job.getNextAttemptAt()).toMillis()).isBetween(2_000L, 6_000L);
		assertThat(job.getDeadlineAt()).isNotNull();
		assertThat(job.getDeadlineAt()).isAfter(Instant.now().plus(Duration.ofMinutes(60)));
		assertThat(jobCount("WEBHOOK", t.getId())).isZero();
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
	}

	@Test
	void everyPayGetsItsOwnShortRef() throws Exception {
		Merchant m = payphoneMerchant();
		List<String> refs = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			Seeded s = seedOpenSession(m, "1.00");
			pay(s.token()).andExpect(status().isOk());
		}
		entityManager.flush();
		refs.addAll(jdbc.queryForList("select gateway_client_ref from transactions", String.class));
		assertThat(refs).hasSize(5).doesNotHaveDuplicates();
	}

	// ---- pay: initiation failures ----

	@Test
	void payphoneErrorFailsTheTransactionAnswers502AndCancelsTheVerifyJob() throws Exception {
		Merchant m = payphoneMerchant();
		PAYPHONE.createLink = r -> new Reply(400, "{\"message\":\"boom " + TOKEN + "\",\"errorCode\":800}");
		Seeded s = seedOpenSession(m, "10.05");

		var response = pay(s.token()).andExpect(status().isBadGateway()).andReturn().getResponse();
		assertThat(response.getHeader("Retry-After")).isNotBlank();
		assertThat(response.getContentType()).contains("application/problem+json");
		assertThat(response.getContentAsString()).contains("The payment provider could not create the payment link.")
				.doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("boom");

		entityManager.flush();
		entityManager.clear();
		Transaction t = onlyTransactionOf(m);
		assertThat(statusOf(t)).isEqualTo("FAILED");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("SKIPPED");
		assertThat(jdbc.queryForObject("select payment_url from transactions where id = ?", String.class, t.getId()))
				.isNull();
		assertThat(sessions.findById(s.session().getId()).orElseThrow().getStatus().name()).isEqualTo("COMPLETED");
		assertThat(capturedLogs()).doesNotContain(TOKEN).doesNotContain(STORE);
		// The cancelled job never runs: the worker has nothing to do for it.
		makeJobDue("VERIFY", t);
		worker.runOnce();
		assertThat(PAYPHONE.saleRequests()).isEmpty();
	}

	@Test
	void anUnsafeReturnedUrlIsTreatedAsAFailedInitiation() throws Exception {
		Merchant m = payphoneMerchant();
		PAYPHONE.createLink = r -> Reply.ok("https://evilpayphone.app/steal");
		Seeded s = seedOpenSession(m, "10.05");
		String raw = pay(s.token()).andExpect(status().isBadGateway()).andReturn().getResponse().getContentAsString();
		assertThat(raw).doesNotContain("evilpayphone");
		entityManager.flush();
		assertThat(statusOf(onlyTransactionOf(m))).isEqualTo("FAILED");
	}

	@Test
	void anUnreachablePayphoneIsA502TooAndTheSessionCannotBePaidAgain() throws Exception {
		Merchant m = payphoneMerchant();
		PAYPHONE.createLink = r -> Reply.status(503);
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isBadGateway());
		pay(s.token()).andExpect(status().isGone());
		assertThat(transactions.count()).isEqualTo(1);
	}

	// ---- VERIFY job ----

	@Test
	void verifyApprovesWithThePayphoneTransactionIdAndQueuesTheWebhookOnce() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		String ref = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class,
				t.getId());
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":424242}");

		runVerify(t);

		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(PAYPHONE.saleRequests().get(0).path()).isEqualTo("/api/Sale/client/" + ref);
		assertThat(PAYPHONE.saleRequests().get(0).header("Authorization")).isEqualTo("Bearer " + TOKEN);
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(jdbc.queryForObject("select gateway_reference from transactions where id = ?", String.class,
				t.getId())).isEqualTo("424242");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("DONE");
	}

	@Test
	void verifyCancelsWhenPayphoneCanceled() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionStatus\":\"Canceled\",\"transactionId\":9}");
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("CANCELED");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("DONE");
	}

	@Test
	void verifyKeepsWaitingWhilePendingOrNotFound() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":1}");
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");
		PAYPHONE.sale = r -> Reply.status(404);
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");
		assertThat(jobCount("WEBHOOK", t.getId())).isZero();
	}

	@Test
	void verifyAppliesOnlyFromPendingSoTheWebhookIsQueuedExactlyOnce() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionId\":1}");
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("APPROVED");

		// A second, late result (even a contradictory one) changes nothing.
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionId\":2}");
		assertThat(payments.applyResult(t.getId(),
				com.kodicia.billing.transactions.adapter.ChargeResult.declined("2"))).isFalse();
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select gateway_reference from transactions where id = ?", String.class,
				t.getId())).isEqualTo("1");
	}

	@Test
	void verifyOnAnAlreadySettledTransactionJustFinishesTheJob() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		payments.applyResult(t.getId(), com.kodicia.billing.transactions.adapter.ChargeResult.approved("x"));
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2}");
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(PAYPHONE.saleRequests()).isEmpty();
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("DONE");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void waitingFollowsTheFiveFiveTenTenFifteenFifteenThenThirtySecondSchedule() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.status(404);
		long[] expected = { 5, 5, 10, 10, 15, 15, 30, 30, 30 };
		for (int i = 0; i < expected.length; i++) {
			entityManager.flush();
			makeJobDue("VERIFY", t);
			Instant before = Instant.now();
			worker.runOnce();
			entityManager.flush();
			Instant after = Instant.now();
			Instant next = instantOf("select next_attempt_at from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
					t.getId());
			assertThat(next).as("run " + (i + 1)).isBetween(before.plusSeconds(expected[i]).minusMillis(50),
					after.plusSeconds(expected[i]).plusMillis(50));
			assertThat(jdbc.queryForObject("select attempts from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
					Integer.class, t.getId())).isEqualTo(i + 1);
			entityManager.clear();
		}
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
	}

	@Test
	void afterTheLinkExpiryPlusTwoMinutesGraceTheTransactionFailsAndTheJobFinishes() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.status(404);

		// Inside the grace period: still waiting.
		entityManager.flush();
		jdbc.update("update transactions set payment_expires_at = ? where id = ?",
				Timestamp.from(Instant.now().minusSeconds(60)), t.getId());
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");

		// Past the grace period: EXPIRED, webhook queued once, job done, nothing leaked.
		jdbc.update("update transactions set payment_expires_at = ? where id = ?",
				Timestamp.from(Instant.now().minusSeconds(121)), t.getId());
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("EXPIRED");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("DONE");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select gateway_reference from transactions where id = ?", String.class,
				t.getId())).isNull();
		assertThat(jdbc.queryForObject("select last_error from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
				String.class, t.getId())).doesNotContain(TOKEN);
	}

	@Test
	void aTransactionThatNeverGotItsLinkIsFinalizedAfterTheTtlHasElapsed() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		// The crash between commit and initiation: only the DB part of the pay exists.
		Transaction t = payments.open(s.session().getId()).transaction();
		entityManager.flush();
		assertThat(jdbc.queryForObject("select payment_url from transactions where id = ?", String.class, t.getId()))
				.isNull();
		PAYPHONE.sale = r -> Reply.status(404);

		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("PENDING");

		jdbc.update("update transactions set created_at = ? where id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofHours(1)).minusSeconds(130)), t.getId());
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("FAILED");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	@Test
	void outboxDeadlineIsASafetyNetThatFailsThePendingTransaction() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.status(404);
		entityManager.flush();
		jdbc.update("update outbox_jobs set deadline_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), t.getId());
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("EXPIRED");
		assertThat(jobStatus("VERIFY", t.getId())).isIn("DEAD", "DONE");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
	}

	// ---- errors calling Payphone never finalize ----

	@Test
	void unauthorizedFromPayphoneRetriesWithAFixedReasonAndNeverFinalizes() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		PAYPHONE.sale = r -> Reply.status(401);

		runVerify(t);

		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");
		String lastError = jdbc.queryForObject(
				"select last_error from outbox_jobs where type = 'VERIFY' and aggregate_id = ?", String.class,
				t.getId());
		assertThat(lastError).isNotBlank().doesNotContain(TOKEN).doesNotContain(STORE);
		assertThat(capturedLogs()).doesNotContain(TOKEN).doesNotContain(STORE);
		assertThat(jobCount("WEBHOOK", t.getId())).isZero();
	}

	@Test
	void serverErrorsAndTimeoutsRetryWithoutFinalizing() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		for (int status : new int[] { 500, 502, 503, 429, 403 }) {
			PAYPHONE.sale = r -> Reply.status(status);
			runVerify(t);
			assertThat(statusOf(t)).as("HTTP " + status).isEqualTo("AWAITING_PAYMENT");
			assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");
		}
		PAYPHONE.sale = r -> Reply.ok("<html>not json</html>");
		runVerify(t);
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
	}

	@Test
	void unusableStoredCredentialsRetryWithoutCallingPayphone() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		jdbc.update("update tenant_gateways set credentials_encrypted = ? where id = ?", cipher.encrypt("{}"),
				m.tenantGateway().getId());
		runVerify(t);
		assertThat(PAYPHONE.saleRequests()).isEmpty();
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");
	}

	@Test
	void storedCredentialsUnderAnUnknownKeyIdRetryTheVerifyJobWithoutCallingPayphone() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		jdbc.update("update tenant_gateways set credentials_encrypted = ? where id = ?",
				com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}"), m.tenantGateway().getId());
		runVerify(t);
		assertThat(PAYPHONE.saleRequests()).isEmpty();
		assertThat(statusOf(t)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("PENDING");
	}

	@Test
	void creatingTheLinkWithCredentialsUnderAnUnknownKeyIdIsALinkFailureNotA500() throws Exception {
		Merchant m = payphoneMerchant();
		jdbc.update("update tenant_gateways set credentials_encrypted = ? where id = ?",
				com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}"), m.tenantGateway().getId());
		entityManager.clear();
		Seeded s = seedOpenSession(m, "10.05");

		var response = pay(s.token()).andExpect(status().isBadGateway()).andReturn().getResponse();

		assertThat(response.getContentAsString()).contains("The payment provider could not create the payment link.");
		assertThat(PAYPHONE.linkRequests()).isEmpty();
		entityManager.flush();
		entityManager.clear();
		assertThat(statusOf(onlyTransactionOf(m))).isEqualTo("FAILED");
	}

	// ---- result: action and on-demand check ----

	@Test
	void resultCarriesTheActionWhilePendingAndChecksPayphoneOnDemandThrottled() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());

		ResultActions r = result(s.token()).andExpect(status().isOk())
				.andExpect(jsonPath("$.paymentStatus").value("AWAITING_PAYMENT"))
				.andExpect(jsonPath("$.action.type").value("OPEN_URL"))
				.andExpect(jsonPath("$.action.url").value("https://payp.page.link/aYu55"));
		assertThat(body(r).get("action").get("expiresAt").asString()).isNotBlank();
		assertThat(body(r).propertyNames())
				.containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action", "phase");
		assertThat(PAYPHONE.saleRequests()).as("first poll checks").hasSize(1);

		result(s.token()).andExpect(status().isOk());
		result(s.token()).andExpect(status().isOk());
		assertThat(PAYPHONE.saleRequests()).as("polls inside the interval do not hit Payphone").hasSize(1);

		entityManager.flush();
		jdbc.update("update transactions set last_checked_at = ?", Timestamp.from(Instant.now().minusSeconds(4)));
		entityManager.clear();
		result(s.token()).andExpect(status().isOk());
		assertThat(PAYPHONE.saleRequests()).as("after the interval it checks again").hasSize(2);
	}

	@Test
	void anOnDemandApprovalSettlesTheTransactionAndDropsTheAction() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionId\":77}");

		ResultActions r = result(s.token()).andExpect(status().isOk())
				.andExpect(jsonPath("$.paymentStatus").value("APPROVED"));
		assertThat(body(r).has("action")).isFalse();
		entityManager.flush();
		Transaction t = onlyTransactionOf(m);
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select gateway_reference from transactions where id = ?", String.class,
				t.getId())).isEqualTo("77");

		// The VERIFY job finds the transaction settled: no second webhook.
		runVerify(t);
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(body(result(s.token())).has("action")).isFalse();
	}

	@Test
	void anOnDemandFailureStillAnswersPendingAndNeverFinalizes() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		PAYPHONE.sale = r -> Reply.status(401);
		result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("AWAITING_PAYMENT"))
				.andExpect(jsonPath("$.action.type").value("OPEN_URL"));
		entityManager.flush();
		assertThat(statusOf(onlyTransactionOf(m))).isEqualTo("AWAITING_PAYMENT");
		assertThat(capturedLogs()).doesNotContain(TOKEN);
	}

	@Test
	void noActionOnceTheLinkExpiredOrWithoutAUrlAndNoOnDemandCheckThen() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		entityManager.flush();
		jdbc.update("update transactions set payment_expires_at = ?", Timestamp.from(Instant.now().minusSeconds(5)));
		entityManager.clear();
		PAYPHONE.requests.clear();

		ResultActions r = result(s.token()).andExpect(status().isOk())
				.andExpect(jsonPath("$.paymentStatus").value("AWAITING_PAYMENT"));
		assertThat(body(r).has("action")).isFalse();
		assertThat(PAYPHONE.saleRequests()).isEmpty();

		entityManager.flush();
		jdbc.update("update transactions set payment_url = null, payment_expires_at = null");
		entityManager.clear();
		assertThat(body(result(s.token())).has("action")).isFalse();
		assertThat(PAYPHONE.saleRequests()).isEmpty();
	}

	@Test
	void serverChargeGatewaysKeepTheOldResultShape() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		var pay = pay(s.token()).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(json.readTree(pay).propertyNames()).containsExactlyInAnyOrder("transactionPublicId",
				"status");
		ResultActions r = result(s.token()).andExpect(status().isOk());
		assertThat(body(r).propertyNames()).containsExactlyInAnyOrder("sessionStatus", "paymentStatus",
				"completedAt");
	}

	// ---- reconciler ----

	@Test
	void theChargeReconcilerNeverQueuesAChargeForALinkTransaction() throws Exception {
		Merchant m = payphoneMerchant();
		Transaction t = paid(m);
		entityManager.flush();
		jdbc.update("update transactions set created_at = ? where id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(30))), t.getId());
		entityManager.clear();
		reconciler.reconcile();
		assertThat(jobCount("CHARGE", t.getId())).isZero();
	}

	// ---- no secret anywhere ----

	@Test
	void theTokenAndStoreIdNeverReachLogsJobsOrResponsesAcrossTheWholeFlow() throws Exception {
		Merchant m = payphoneMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		PAYPHONE.sale = r -> Reply.status(401);
		String payBody = pay(s.token()).andReturn().getResponse().getContentAsString();
		Transaction t = onlyTransactionOf(m);
		runVerify(t);
		String resultBody = result(s.token()).andReturn().getResponse().getContentAsString();
		entityManager.flush();
		String jobs = String.join("|", jdbc.queryForList(
				"select coalesce(last_error, '') || coalesce(cast(payload as varchar), '') from outbox_jobs",
				String.class));
		for (String text : List.of(payBody, resultBody, jobs, capturedLogs())) {
			assertThat(text).doesNotContain(TOKEN).doesNotContain(STORE);
		}
	}
}
