package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.reports.service.ReportsService;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.LinkInitiationJobHandler;
import com.kodicia.billing.transactions.service.PaymentVerifyJobHandler;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The link creation queue (T28a) over the real stack with the fake Payphone server and a hand-moved clock: 6 links per
 * minute (a slot every 10 s) and a 30 s maximum queue wait. Rolled back per test; the committed (real transaction) and
 * concurrency behaviour is in {@link PayphoneQueueCommittedFlowTest}.
 */
public class PayphoneQueueTest extends QueueTestSupport {

	static final String INITIATE = LinkInitiationJobHandler.TYPE;

	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	OutboxService outbox;
	@Autowired
	ReportsService reports;
	@Autowired
	com.kodicia.billing.transactions.usecase.GetCheckoutResult getCheckoutResult;

	private Instant plus(Instant t, long seconds) {
		return t.plusSeconds(seconds);
	}

	// ---- below the budget: today's behaviour ----

	@Test
	void belowTheBudgetTheLinkIsCreatedAtOnceAndNothingAboutAQueueIsAnswered() throws Exception {
		Merchant m = payphoneMerchant();

		Paid p = payOnce(m);

		assertThat(p.status()).isEqualTo(200);
		assertThat(names(p.body())).containsExactlyInAnyOrder("transactionPublicId", "status", "action");
		assertThat(p.body().get("status").asString()).isEqualTo("PENDING");
		assertThat(p.body().get("action").get("url").asString()).isEqualTo("https://payp.page.link/aYu55");
		Long id = transactionIdOf(p.seeded());
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(jobCount(INITIATE, id)).isZero();
		assertThat(jobCount("VERIFY", id)).isEqualTo(1);
		assertThat(linkSlotOf(id)).as("an immediate link has no queue slot").isNull();
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|-" + ">PENDING",
				"LINK_CREATED|-|WIDGET|PENDING>AWAITING_PAYMENT");
		assertThat(PAYPHONE.linkRequests()).hasSize(1);
	}

	@Test
	void aWaitOfOneSecondOrLessIsStillImmediateAndMoreThanThatIsQueued() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();

		Paid first = payOnce(m);
		clock.set(plus(t0, 9));
		Paid second = payOnce(m);
		Paid third = payOnce(m);

		assertThat(first.body().has("queue")).isFalse();
		assertThat(second.body().has("queue")).as("slot t0+10 at t0+9: a wait of exactly 1 s is immediate").isFalse();
		assertThat(second.body().has("action")).isTrue();
		assertThat(third.body().get("phase").asString()).as("slot t0+20 at t0+9: 11 s").isEqualTo("QUEUED");
		assertThat(PAYPHONE.linkRequests()).hasSize(2);
		assertThat(nextLinkSlotOf(m)).isEqualTo(plus(t0, 30));
	}

	// ---- a burst: slots, answers, positions ----

	@Test
	void aBurstGetsDistinctMonotonicSlotsSpacedByTheBudgetAndTheQueuedAnswerShape() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();

		List<Paid> paid = burst(m, 4);

		assertThat(paid).extracting(Paid::status).containsOnly(200);
		Paid first = paid.get(0);
		assertThat(names(first.body())).containsExactlyInAnyOrder("transactionPublicId", "status", "action");
		for (int i = 1; i < 4; i++) {
			JsonNode b = paid.get(i).body();
			assertThat(names(b)).containsExactlyInAnyOrder("transactionPublicId", "status", "phase", "queue");
			assertThat(b.get("status").asString()).isEqualTo("PENDING");
			assertThat(b.get("phase").asString()).isEqualTo("QUEUED");
			assertThat(names(b.get("queue"))).containsExactlyInAnyOrder("position", "estimatedWaitSeconds");
			assertThat(b.get("queue").get("position").asInt()).isEqualTo(i);
			assertThat(b.get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(SPACING_SECONDS * i);
			assertThat(b.has("action")).isFalse();
		}
		sync();
		List<Instant> slots = jdbc.queryForList("select link_slot_at from transactions where status = 'QUEUED' "
				+ "order by link_slot_at, id", Timestamp.class).stream().map(Timestamp::toInstant).toList();
		assertThat(slots).containsExactly(plus(t0, 10), plus(t0, 20), plus(t0, 30));
		assertThat(nextLinkSlotOf(m)).as("the next free slot").isEqualTo(plus(t0, 40));
		assertThat(rateStateRows(m)).isEqualTo(1);
		assertThat(PAYPHONE.linkRequests()).as("only the first link was created synchronously").hasSize(1);
		for (int i = 1; i < 4; i++) {
			Long id = transactionIdOf(paid.get(i).seeded());
			assertThat(statusOfId(id)).isEqualTo("QUEUED");
			assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING",
					"LINK_QUEUED|-|WIDGET|PENDING>QUEUED");
			assertThat(jobCount(INITIATE, id)).isEqualTo(1);
			assertThat(jdbc.queryForObject("select payment_url from transactions where id = ?", String.class, id))
					.isNull();
			assertThat(jdbc.queryForObject("select status from checkout_sessions where id = ?", String.class,
					paid.get(i).seeded().session().getId())).isEqualTo("COMPLETED");
		}
	}

	@Test
	void theQueuedTransactionStoresTheSlotAndTheTwoJobsAreScheduledFromIt() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		sync();

		assertThat(linkSlotOf(id)).isEqualTo(plus(t0, 10));
		OutboxJob initiate = jobs.findByTypeAndAggregateId(INITIATE, id).orElseThrow();
		OutboxJob verify = jobs.findByTypeAndAggregateId("VERIFY", id).orElseThrow();
		Instant deadline = plus(t0, 10).plus(Duration.ofHours(1)).plus(PaymentVerifyJobHandler.GRACE)
				.plus(PaymentVerifyJobHandler.DEADLINE_SLACK);
		assertThat(initiate.getNextAttemptAt()).as("the link job is due at its slot").isEqualTo(plus(t0, 10));
		assertThat(initiate.getDeadlineAt()).as("deadline counted from the slot and the TTL").isEqualTo(deadline);
		assertThat(initiate.getPayload()).isNull();
		assertThat(verify.getNextAttemptAt()).as("the first verification follows the link creation")
				.isEqualTo(plus(t0, 10).plus(PaymentVerifyJobHandler.FIRST_DELAY));
		assertThat(verify.getDeadlineAt()).isEqualTo(deadline);
		assertThat(jobCount("CHARGE", id)).isZero();
	}

	@Test
	void positionsAndEstimatesAreRightAndShrinkAsSlotsPass() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Paid> paid = burst(m, 4);

		JsonNode r1 = resultOf(paid.get(1).seeded());
		JsonNode r2 = resultOf(paid.get(2).seeded());
		JsonNode r3 = resultOf(paid.get(3).seeded());
		assertThat(r1.get("queue").get("position").asInt()).isEqualTo(1);
		assertThat(r2.get("queue").get("position").asInt()).isEqualTo(2);
		assertThat(r3.get("queue").get("position").asInt()).isEqualTo(3);
		assertThat(r1.get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(10);
		assertThat(r2.get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(20);
		assertThat(r3.get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(30);

		// Half a second into the wait: the estimate is the ceiling of what is left.
		clock.set(t0.plusMillis(500));
		assertThat(resultOf(paid.get(1).seeded()).get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(10);
		assertThat(resultOf(paid.get(3).seeded()).get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(30);
		clock.set(t0.plusMillis(10_500));
		JsonNode late = resultOf(paid.get(1).seeded());
		assertThat(late.get("queue").get("estimatedWaitSeconds").asLong()).as("past its slot, never negative")
				.isZero();
		assertThat(late.get("queue").get("position").asInt()).isEqualTo(1);
		assertThat(resultOf(paid.get(2).seeded()).get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(10);

		// The first queued link is created at its slot: the others move up.
		runWorkerAt(plus(t0, 10));
		assertThat(resultOf(paid.get(1).seeded()).has("queue")).isFalse();
		JsonNode up2 = resultOf(paid.get(2).seeded());
		JsonNode up3 = resultOf(paid.get(3).seeded());
		assertThat(up2.get("queue").get("position").asInt()).isEqualTo(1);
		assertThat(up2.get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(10);
		assertThat(up3.get("queue").get("position").asInt()).isEqualTo(2);
		assertThat(up3.get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(20);
	}

	// ---- fairness and independence ----

	@Test
	void gatewaysOfDifferentTenantsHaveIndependentQueues() throws Exception {
		Merchant a = payphoneMerchant();
		Merchant b = payphoneMerchant();
		Instant t0 = clock.instant();

		List<Paid> aPays = burst(a, 3);
		Paid b1 = payOnce(b);
		Paid b2 = payOnce(b);

		assertThat(b1.body().has("queue")).as("B does not queue behind A").isFalse();
		assertThat(b1.body().has("action")).isTrue();
		assertThat(b2.body().get("queue").get("position").asInt()).as("positions count only B's own gateway")
				.isEqualTo(1);
		assertThat(b2.body().get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(10);
		assertThat(aPays.get(2).body().get("queue").get("position").asInt()).isEqualTo(2);
		assertThat(nextLinkSlotOf(a)).isEqualTo(plus(t0, 30));
		assertThat(nextLinkSlotOf(b)).isEqualTo(plus(t0, 20));
		assertThat(rateStateRows(a)).isEqualTo(1);
		assertThat(rateStateRows(b)).isEqualTo(1);
		// A's third pay is still second in line after B's activity.
		assertThat(resultOf(aPays.get(2).seeded()).get("queue").get("position").asInt()).isEqualTo(2);
	}

	@Test
	void theQueueIsStrictlyFirstComeFirstServedBySlot() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Paid> paid = burst(m, 4);

		runWorkerAt(plus(t0, 30));

		// All slots are due: the links are created in slot order, one per job.
		sync();
		List<String> clientRefs = jdbc.queryForList("select gateway_client_ref from transactions "
				+ "order by link_slot_at nulls first, id", String.class);
		List<String> requested = PAYPHONE.linkRequests().stream()
				.map(r -> clientRefOf(r.body())).toList();
		assertThat(requested).as("requests reach Payphone in slot order").containsExactlyElementsOf(clientRefs);
		assertThat(paid).hasSize(4);
	}

	private String clientRefOf(String body) {
		try {
			return json.readTree(body).get("clientTransactionId").asString();
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	// ---- the INITIATE_LINK job ----

	@Test
	void theJobCreatesTheLinkAtItsSlotNotBeforeAndVerifyThenWorksAsForASynchronousLink() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		PAYPHONE.requests.clear();
		linkCreations.clear();

		runWorkerAt(plus(t0, 9));
		assertThat(PAYPHONE.linkRequests()).as("not before its slot").isEmpty();
		assertThat(statusOfId(id)).isEqualTo("QUEUED");

		runWorkerAt(plus(t0, 10));
		assertThat(PAYPHONE.linkRequests()).hasSize(1);
		assertThat(linkCreations).containsExactly(plus(t0, 10));
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		String ref = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
		assertThat(clientRefOf(PAYPHONE.linkRequests().get(0).body())).as("the stored reference is reused")
				.isEqualTo(ref);
		assertThat(jdbc.queryForObject("select payment_url from transactions where id = ?", String.class, id))
				.isEqualTo("https://payp.page.link/aYu55");
		assertThat(instantOf("select payment_expires_at from transactions where id = ?", id))
				.as("the link TTL starts at creation, not at pay time").isEqualTo(plus(t0, 10).plus(Duration.ofHours(1)));
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED",
				"LINK_CREATED|-|WORKER|QUEUED>AWAITING_PAYMENT");
		assertThat(jobStatus(INITIATE, id)).isEqualTo("DONE");
		assertThat(jobStatus("VERIFY", id)).isEqualTo("PENDING");

		// The first verification follows the link creation and works as for a synchronous link.
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":99}");
		runWorkerAt(plus(t0, 14));
		assertThat(PAYPHONE.saleRequests().stream().filter(r -> r.path().endsWith("/" + ref)))
				.as("not before the link exists plus the first delay").isEmpty();
		runWorkerAt(plus(t0, 15));
		assertThat(PAYPHONE.saleRequests().stream().filter(r -> r.path().endsWith("/" + ref)))
				.extracting(r -> r.path()).containsExactly("/api/Sale/client/" + ref);
		assertThat(statusOfId(id)).isEqualTo("APPROVED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
	}

	@Test
	void aBurstNeverCreatesMoreLinksThanTheBudgetInAnySixtySecondWindow() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		// Slots at t0, +10, ... +30; then more pays as time passes keep the queue filled up to the maximum wait.
		burst(m, 4);
		for (int second = 1; second <= 150; second++) {
			clock.set(plus(t0, second));
			if (second % 5 == 0) {
				payOnce(m);
			}
			runWorkerAt(plus(t0, second));
		}

		assertThat(linkCreations.size()).isGreaterThan(8);
		for (int i = 0; i < linkCreations.size(); i++) {
			Instant start = linkCreations.get(i);
			long inWindow = linkCreations.stream().filter(c -> !c.isBefore(start) && c.isBefore(start.plusSeconds(60)))
					.count();
			assertThat(inWindow).as("links created in [%s, +60s)", start).isLessThanOrEqualTo(6);
		}
	}

	@Test
	void aFailureInTheJobMatchesTheSynchronousFailurePath() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		PAYPHONE.createLink = r -> new Reply(400, "{\"message\":\"boom " + TOKEN + "\",\"errorCode\":800}");

		runWorkerAt(plus(t0, 10));

		assertThat(statusOfId(id)).isEqualTo("FAILED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED",
				"LINK_FAILED|LINK_CREATION_FAILED|WORKER|QUEUED>FAILED");
		assertThat(jobCount("WEBHOOK", id)).as("exactly one webhook").isEqualTo(1);
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", id).orElseThrow().getPayload()).containsEntry("type",
				"transaction.failed");
		assertThat(jobStatus("VERIFY", id)).as("the verification job is withdrawn").isEqualTo("SKIPPED");
		assertThat(jobStatus(INITIATE, id)).isEqualTo("DONE");
		assertThat(jdbc.queryForObject("select payment_url from transactions where id = ?", String.class, id)).isNull();
		JsonNode result = resultOf(queued.seeded());
		assertThat(result.get("paymentStatus").asString()).isEqualTo("FAILED");
		assertThat(names(result)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt");
		assertThat(capturedLogs()).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("boom");
		String lastErrors = String.join("|", jdbc.queryForList("select coalesce(last_error, '') from outbox_jobs",
				String.class));
		assertThat(lastErrors).doesNotContain(TOKEN).doesNotContain("boom");

		// A second run changes nothing: still one webhook, one failure event.
		runWorkerAt(plus(t0, 40));
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
		assertThat(eventRows(id)).hasSize(3);
	}

	@Test
	void theJobIsIdempotentAfterARestartAndAfterACrashBeforeTheCall() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		PAYPHONE.requests.clear();

		runWorkerAt(plus(t0, 10));
		assertThat(PAYPHONE.linkRequests()).hasSize(1);
		assertThat(eventRows(id)).hasSize(3);

		// The same job runs again (a restart replays it): nothing happens.
		sync();
		jdbc.update("update outbox_jobs set status = 'PENDING', locked_at = null, next_attempt_at = ? "
				+ "where type = ? and aggregate_id = ?", Timestamp.from(plus(t0, 11)), INITIATE, id);
		runWorkerAt(plus(t0, 12));
		assertThat(PAYPHONE.linkRequests()).as("one link only").hasSize(1);
		assertThat(eventRows(id)).hasSize(3);
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");

		// A job whose worker died after claiming it (before the call) is recovered and creates the link exactly once.
		Paid third = payOnce(m);
		Long id3 = transactionIdOf(third.seeded());
		sync();
		Instant slot3 = linkSlotOf(id3);
		clock.set(slot3);
		sync();
		jdbc.update("update outbox_jobs set status = 'PROCESSING', locked_at = ? where type = ? and aggregate_id = ?",
				Timestamp.from(slot3), INITIATE, id3);
		assertThat(PAYPHONE.linkRequests()).hasSize(1);
		runWorkerAt(slot3.plusSeconds(60 * 6));
		assertThat(outbox.requeueStale()).isEqualTo(1);
		runWorkerAt(slot3.plusSeconds(60 * 6 + 1));
		assertThat(PAYPHONE.linkRequests()).as("the recovered job created its link once").hasSize(2);
		assertThat(statusOfId(id3)).isEqualTo("AWAITING_PAYMENT");
		runWorkerAt(slot3.plusSeconds(60 * 6 + 3));
		assertThat(PAYPHONE.linkRequests()).hasSize(2);
	}

	@Test
	void theJobDoesNothingForATransactionThatIsNoLongerQueued() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		PAYPHONE.requests.clear();
		sync();
		jdbc.update("update transactions set status = 'FAILED' where id = ?", id);

		runWorkerAt(plus(t0, 10));

		assertThat(PAYPHONE.linkRequests()).isEmpty();
		assertThat(statusOfId(id)).isEqualTo("FAILED");
		assertThat(jobStatus(INITIATE, id)).isEqualTo("DONE");
	}

	// ---- backpressure ----

	@Test
	void whenTheWaitWouldExceedTheMaximumThePayIsRefusedBeforeCreatingAnything() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		burst(m, 4);
		sync();
		long transactionsBefore = jdbc.queryForObject("select count(*) from transactions", Long.class);
		long eventsBefore = jdbc.queryForObject("select count(*) from transaction_events", Long.class);
		long jobsBefore = jdbc.queryForObject("select count(*) from outbox_jobs", Long.class);
		Instant nextBefore = nextLinkSlotOf(m);
		assertThat(nextBefore).isEqualTo(plus(t0, 40));
		Seeded s = seedOpenSession(m, "10.00");

		Paid refused = payOnce(m, s);

		assertThat(refused.status()).isEqualTo(503);
		assertThat(refused.contentType()).contains("application/problem+json");
		assertThat(refused.body().get("detail").asString())
				.isEqualTo("The payment provider is busy. Please retry in a few seconds.");
		assertThat(refused.body().get("status").asInt()).isEqualTo(503);
		assertThat(refused.retryAfter()).as("the wait (40 s) rounded up").isEqualTo("40");
		assertThat(refused.raw()).doesNotContain(TOKEN).doesNotContain(STORE);
		sync();
		assertThat(jdbc.queryForObject("select count(*) from transactions", Long.class)).isEqualTo(transactionsBefore);
		assertThat(jdbc.queryForObject("select count(*) from transaction_events", Long.class)).isEqualTo(eventsBefore);
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs", Long.class)).isEqualTo(jobsBefore);
		assertThat(nextLinkSlotOf(m)).as("no slot was consumed").isEqualTo(nextBefore);
		assertThat(jdbc.queryForObject("select status from checkout_sessions where id = ?", String.class,
				s.session().getId())).as("the session stays open").isEqualTo("OPEN");

		// Ten seconds later the wait is 30 s: the very same session can be paid.
		clock.advance(Duration.ofSeconds(10));
		Paid retried = payOnce(m, s);
		assertThat(retried.status()).isEqualTo(200);
		assertThat(retried.body().get("phase").asString()).isEqualTo("QUEUED");
		assertThat(retried.body().get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(30);
		assertThat(nextLinkSlotOf(m)).isEqualTo(plus(t0, 50));
	}

	// ---- deadline of a queued transaction ----

	@Test
	void aQueuedTransactionThatHitsItsDeadlineEndsFailedWithLinkCreationFailed() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		sync();
		// The link job never runs (for example the worker was down): only the verification job is left to decide.
		jdbc.update("update outbox_jobs set status = 'SKIPPED' where type = ? and aggregate_id = ?", INITIATE, id);
		PAYPHONE.requests.clear();
		Instant slot = plus(t0, 10);
		Duration ttlPlusGrace = Duration.ofHours(1).plus(PaymentVerifyJobHandler.GRACE);

		// Past the pay-time based deadline but before the slot based one: still waiting, and Payphone is never asked.
		runWorkerAt(t0.plus(ttlPlusGrace).plusSeconds(5));
		assertThat(statusOfId(id)).isEqualTo("QUEUED");
		assertThat(PAYPHONE.saleRequests()).as("there is no link to ask about").isEmpty();
		assertThat(jobStatus("VERIFY", id)).isEqualTo("PENDING");

		makeVerifyDue(id);
		runWorkerAt(slot.plus(ttlPlusGrace));
		assertThat(statusOfId(id)).isEqualTo("FAILED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED",
				"LINK_FAILED|LINK_CREATION_FAILED|WORKER|QUEUED>FAILED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", id).orElseThrow().getPayload()).containsEntry("type",
				"transaction.failed");
		assertThat(PAYPHONE.saleRequests()).isEmpty();
		sync();
		ReportRange range = new ReportRange(t0.minus(Duration.ofDays(1)), t0.plus(Duration.ofDays(1)));
		Summary summary = reports.summary(m.tenant().getId(), range);
		assertThat(summary.failed().count()).as("the queued one: report bucket failed").isEqualTo(1);
		assertThat(summary.expired().count()).as("the first one had its link: expired").isEqualTo(1);
	}

	private void makeVerifyDue(Long id) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(clock.instant().minus(Duration.ofDays(1))), id);
	}

	// ---- limits ----

	@Test
	void aQueuedTransactionCountsForTheLimitsAndFreesItsQuotaWhenItFails() throws Exception {
		Merchant m = payphoneMerchant();
		setLimits(m, null, 2, null);
		Instant t0 = clock.instant();
		Paid first = payOnce(m);
		Paid second = payOnce(m);
		assertThat(first.status()).isEqualTo(200);
		assertThat(second.body().get("phase").asString()).isEqualTo("QUEUED");
		Instant nextBefore = nextLinkSlotOf(m);

		Paid third = payOnce(m);
		assertThat(third.status()).as("the queued one holds a quota unit").isEqualTo(422);
		assertThat(nextLinkSlotOf(m)).as("a refused pay takes no slot").isEqualTo(nextBefore);

		PAYPHONE.createLink = r -> Reply.status(400);
		runWorkerAt(plus(t0, 10));
		assertThat(statusOfId(transactionIdOf(second.seeded()))).isEqualTo("FAILED");

		Paid fourth = payOnce(m, third.seeded());
		assertThat(fourth.status()).as("the failed transaction freed its quota").isEqualTo(200);
	}

	// ---- the result endpoint ----

	@Test
	void phaseAndQueueAppearOnlyInTheirPhase() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		Paid first = payOnce(m);
		Paid queued = payOnce(m);

		JsonNode whileQueued = resultOf(queued.seeded());
		assertThat(names(whileQueued)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "phase",
				"queue");
		assertThat(whileQueued.get("paymentStatus").asString()).isEqualTo("QUEUED");
		assertThat(whileQueued.get("phase").asString()).isEqualTo("QUEUED");
		assertThat(whileQueued.get("sessionStatus").asString()).isEqualTo("COMPLETED");
		assertThat(names(whileQueued.get("queue"))).containsExactlyInAnyOrder("position", "estimatedWaitSeconds");
		String raw = whileQueued.toString();
		assertThat(raw).doesNotContain(queued.body().get("transactionPublicId").asString())
				.doesNotContain(m.tenant().getPublicId().toString()).doesNotContain("\"id\"");

		JsonNode ready = resultOf(first.seeded());
		assertThat(names(ready)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action",
				"phase");
		assertThat(ready.get("phase").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(ready.has("queue")).isFalse();

		runWorkerAt(plus(t0, 10));
		JsonNode nowReady = resultOf(queued.seeded());
		assertThat(names(nowReady)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action",
				"phase");
		assertThat(nowReady.get("phase").asString()).isEqualTo("AWAITING_PAYMENT");

		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionId\":5}");
		clock.advance(Duration.ofSeconds(5));
		JsonNode approved = resultOf(first.seeded());
		assertThat(approved.get("paymentStatus").asString()).isEqualTo("APPROVED");
		assertThat(names(approved)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt");
	}

	@Test
	void theResultOfAQueuedTransactionRunsAFixedNumberOfStatementsWhateverTheQueueLength() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		sync();
		Long sessionId = queued.seeded().session().getId();
		long small = statementsOfResult(sessionId);
		assertThat(getCheckoutResult.execute(sessionId).queue().position()).isEqualTo(1);

		// 20 more queued transactions of the same gateway with earlier slots.
		for (int i = 0; i < 20; i++) {
			Transaction t = seedTransaction(m, "bulk-" + i, "1.00", TransactionStatus.QUEUED, t0);
			jdbc.update("update transactions set link_slot_at = ? where id = ?", Timestamp.from(t0.plusMillis(i)),
					t.getId());
		}
		sync();

		long large = statementsOfResult(sessionId);
		assertThat(getCheckoutResult.execute(sessionId).queue().position()).as("20 ahead + 1").isEqualTo(21);
		assertThat(large).as("no N+1").isEqualTo(small);
		assertThat(small).as("session + transaction + the one count query").isLessThanOrEqualTo(3);
	}

	private long statementsOfResult(Long sessionId) {
		Statistics stats = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		stats.setStatisticsEnabled(true);
		sync();
		stats.clear();
		getCheckoutResult.execute(sessionId);
		return stats.getPrepareStatementCount();
	}

	@Test
	void theOnDemandCheckNeverRunsWhileTheTransactionIsQueued() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		PAYPHONE.requests.clear();

		for (int i = 1; i <= 3; i++) {
			clock.set(plus(t0, 3L * i));
			JsonNode r = resultOf(queued.seeded());
			assertThat(r.get("paymentStatus").asString()).isEqualTo("QUEUED");
		}

		assertThat(PAYPHONE.saleRequests()).isEmpty();
		sync();
		assertThat(jdbc.queryForObject("select last_checked_at from transactions where id = ?", Timestamp.class,
				transactionIdOf(queued.seeded()))).isNull();
	}

	// ---- unlimited adapters ----

	@Test
	void anAdapterThatDeclaresNoBudgetKeepsTodaysBehaviourWhateverTheBurst() throws Exception {
		Merchant m = fakeLinkMerchant();

		List<Paid> paid = burst(m, 8);

		for (Paid p : paid) {
			assertThat(p.status()).isEqualTo(200);
			assertThat(names(p.body())).containsExactlyInAnyOrder("transactionPublicId", "status", "action");
		}
		assertThat(linkAdapter.initiations).hasSize(8);
		assertThat(rateStateRows(m)).as("no state row for an unlimited adapter").isZero();
		sync();
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = ?", Long.class, INITIATE))
				.isZero();
		assertThat(jdbc.queryForObject("select count(*) from transactions where link_slot_at is not null", Long.class))
				.isZero();
	}
}
