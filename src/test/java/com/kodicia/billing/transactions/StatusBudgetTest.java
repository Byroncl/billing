package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.domain.StatusBucket;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.LinkPaymentVerifier;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.service.StatusBudget;
import com.kodicia.billing.transactions.service.PaymentVerifyJobHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The status-query budget (T28b) over the real stack, the fake Payphone server and a hand-moved clock: Payphone's default 25
 * queries per minute with a burst of 5 (links are unlimited here, so every pay links at once). Every Payphone GET, from the
 * VERIFY job and from the on-demand check of the result endpoint, first takes a token of its gateway's bucket; with none the
 * on-demand check is skipped and the VERIFY job is deferred (never failed). The bucket arithmetic itself is in
 * {@code StatusBucketTest}; real threads are in {@link StatusBudgetCommittedTest}.
 */
@TestPropertySource(properties = "kodicia.gateways.payphone.links-per-minute=0")
public class StatusBudgetTest extends QueueTestSupport {

	static final String BUDGET_RESERVED = LinkPaymentVerifier.Result.BUDGET_RESERVED.reason();
	static final String BUDGET_EXHAUSTED = LinkPaymentVerifier.Result.BUDGET_EXHAUSTED.reason();

	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	PaymentService payments;

	private Long linkedTx(Merchant m) throws Exception {
		Paid p = payOnce(m);
		assertThat(p.status()).isEqualTo(200);
		return transactionIdOf(p.seeded());
	}

	private List<Long> linkedTxs(Merchant m, int n) throws Exception {
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			ids.add(linkedTx(m));
		}
		return ids;
	}

	private OutboxJob verifyJob(Long id) {
		sync();
		return jobs.findByTypeAndAggregateId("VERIFY", id).orElseThrow();
	}

	private String clientRefOf(Long id) {
		flush();
		return jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
	}

	private static String refOfPath(String path) {
		return path.substring(path.lastIndexOf('/') + 1);
	}

	// ---- the bucket in action ----

	@Test
	void theFirstChecksUseTheBurstAndTheNextOneIsDeferredNotFailed() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 6);
		Instant deadlineBefore = verifyJob(ids.get(5)).getDeadlineAt();
		PAYPHONE.requests.clear();
		Instant due = t0.plusSeconds(5);

		drainWorkerAt(due);

		assertThat(PAYPHONE.saleRequests()).as("the burst: 5 checks, not 6").hasSize(5);
		for (int i = 0; i < 5; i++) {
			OutboxJob checked = verifyJob(ids.get(i));
			assertThat(checked.getAttempts()).isEqualTo(1);
			assertThat(checked.getNextAttemptAt()).as("the schedule is untouched").isEqualTo(due.plusSeconds(5));
		}
		OutboxJob deferred = verifyJob(ids.get(5));
		assertThat(deferred.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(deferred.getAttempts()).as("a deferral is not a failed attempt").isZero();
		assertThat(deferred.getNextAttemptAt()).as("one refill interval: the time of the next token")
				.isEqualTo(due.plusMillis(2400));
		assertThat(deferred.getLastError()).isEqualTo(BUDGET_RESERVED).doesNotContain(TOKEN).doesNotContain(STORE);
		assertThat(deferred.getDeadlineAt()).as("the deadline is unchanged").isEqualTo(deadlineBefore);
		for (Long id : ids) {
			assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
			assertThat(eventTypes(id)).as("nothing was written to the history").containsExactly("CREATED", "LINK_CREATED");
		}
		assertThat(jobCount("WEBHOOK", ids.get(5))).isZero();
		assertThat(bucketTokens(m)).isEqualByComparingTo("-1");
		assertThat(bucketRefilledAt(m)).isEqualTo(due);
	}

	@Test
	void deniedChecksGetDistinctOrderedDelaysOneRefillIntervalApart() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 9);
		Instant due = t0.plusSeconds(5);

		drainWorkerAt(due);

		List<Instant> next = new ArrayList<>();
		for (int i = 5; i < 9; i++) {
			next.add(verifyJob(ids.get(i)).getNextAttemptAt());
		}
		assertThat(next).as("oldest first, one interval apart: no stampede")
				.containsExactly(due.plusMillis(2400), due.plusMillis(4800), due.plusMillis(7200), due.plusMillis(9600));
		assertThat(next).doesNotHaveDuplicates().isSorted();
		assertThat(bucketTokens(m)).isEqualByComparingTo("-4");
	}

	@Test
	void aReservedCheckIsRedeemedWithoutSpendingASecondToken() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 8);
		Instant due = t0.plusSeconds(5);
		drainWorkerAt(due);
		assertThat(PAYPHONE.saleRequests()).hasSize(5);
		assertThat(bucketTokens(m)).isEqualByComparingTo("-3");

		drainWorkerAt(due.plusMillis(2400));

		assertThat(PAYPHONE.saleRequests()).as("the first deferred job checked now").hasSize(6);
		assertThat(PAYPHONE.saleRequests().get(5).path()).isEqualTo("/api/Sale/client/" + clientRefOf(ids.get(5)));
		assertThat(bucketTokens(m)).as("the promise was already paid for: nothing else was drawn").isEqualByComparingTo("-3");
		assertThat(bucketRefilledAt(m)).isEqualTo(due);
		OutboxJob redeemed = verifyJob(ids.get(5));
		assertThat(redeemed.getAttempts()).as("a real check: it counts").isEqualTo(1);
		assertThat(redeemed.getLastError()).isEqualTo(LinkPaymentVerifier.Result.WAITING.reason());
		assertThat(redeemed.getNextAttemptAt()).as("back on the normal schedule").isEqualTo(due.plusMillis(2400).plusSeconds(5));
		assertThat(verifyJob(ids.get(6)).getAttempts()).as("the others still wait for their turn").isZero();
	}

	@Test
	void theBudgetOnlyDelaysItNeverMakesChecksMoreFrequentThanTheSchedule() throws Exception {
		Merchant m = payphoneMerchant();
		Long id = linkedTx(m);
		List<Long> gaps = new ArrayList<>();
		Instant at = verifyJob(id).getNextAttemptAt();
		for (int i = 0; i < 7; i++) {
			drainWorkerAt(at);
			Instant next = verifyJob(id).getNextAttemptAt();
			gaps.add(Duration.between(at, next).toSeconds());
			at = next;
		}

		assertThat(gaps).as("5, 5, 10, 10, 15, 15 then every 30 s").containsExactly(5L, 5L, 10L, 10L, 15L, 15L, 30L);
		assertThat(PAYPHONE.saleRequests()).hasSize(7);
	}

	@Test
	void aDeepDebtIsNotDeepenedAndTheDelayIsCappedAtTheMaximumWait() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		Long id = linkedTx(m);
		Instant due = t0.plusSeconds(5);
		setBucket(m, "-130", due);
		PAYPHONE.requests.clear();

		drainWorkerAt(due);

		OutboxJob job = verifyJob(id);
		assertThat(PAYPHONE.saleRequests()).isEmpty();
		assertThat(job.getAttempts()).isZero();
		assertThat(job.getNextAttemptAt()).as("capped: a long outage cannot create hour-long delays").isEqualTo(due.plus(StatusBudget.MAX_WAIT));
		assertThat(job.getLastError()).as("nothing was reserved").isEqualTo(BUDGET_EXHAUSTED);
		assertThat(bucketTokens(m)).as("the debt is bounded: nothing more was promised").isEqualByComparingTo("-130");
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
	}

	// ---- deadlines are never held back by the budget ----

	@Test
	void aDelayBeyondTheDeadlineIsCutAtTheDeadlineAndTheDeadlineFinalizesAnUnpaidLinkAsExpired() throws Exception {
		Merchant m = payphoneMerchant();
		Long id = linkedTx(m);
		Instant deadline = instantOf("select payment_expires_at from transactions where id = ?", id)
				.plus(PaymentVerifyJobHandler.GRACE);
		setBucket(m, "-5", deadline.minusSeconds(10));
		PAYPHONE.requests.clear();

		drainWorkerAt(deadline.minusSeconds(10));
		OutboxJob job = verifyJob(id);
		assertThat(job.getNextAttemptAt()).as("14.4 s of wait would pass the deadline: wait for the deadline instead")
				.isEqualTo(deadline);
		assertThat(job.getLastError()).isEqualTo(BUDGET_EXHAUSTED);
		assertThat(job.getAttempts()).isZero();
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");

		drainWorkerAt(deadline);

		assertThat(statusOfId(id)).isEqualTo("EXPIRED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_CREATED|-|WIDGET|PENDING>AWAITING_PAYMENT",
				"EXPIRED|LINK_TTL_ELAPSED|WORKER|AWAITING_PAYMENT>EXPIRED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
		assertThat(PAYPHONE.saleRequests()).as("the budget was exhausted all along").isEmpty();
	}

	@Test
	void aLinkThatWasNeverCreatedStillFailsAtItsDeadlineWhileTheBudgetIsExhausted() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		Seeded s = seedOpenSession(m, "10.00");
		Long id = payments.open(s.session().getId()).transaction().getId();
		sync();
		Instant deadline = t0.plus(Duration.ofHours(1)).plus(PaymentVerifyJobHandler.GRACE);
		setBucket(m, "-60", deadline);
		PAYPHONE.requests.clear();

		drainWorkerAt(deadline);

		assertThat(statusOfId(id)).isEqualTo("FAILED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING",
				"LINK_FAILED|LINK_CREATION_FAILED|WORKER|PENDING>FAILED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
		assertThat(PAYPHONE.saleRequests()).isEmpty();
	}

	// ---- independence ----

	@Test
	void twoTenantGatewaysHaveIndependentBuckets() throws Exception {
		Merchant a = payphoneMerchant();
		Merchant b = payphoneMerchant();
		Instant t0 = clock.instant();
		Long aId = linkedTx(a);
		Long bId = linkedTx(b);
		Instant due = t0.plusSeconds(5);
		setBucket(a, "0", due);
		PAYPHONE.requests.clear();

		drainWorkerAt(due);

		assertThat(PAYPHONE.saleRequests()).extracting(r -> refOfPath(r.path())).containsExactly(clientRefOf(bId));
		assertThat(verifyJob(aId).getNextAttemptAt()).isEqualTo(due.plusMillis(2400));
		assertThat(verifyJob(bId).getAttempts()).isEqualTo(1);
		assertThat(bucketTokens(a)).isEqualByComparingTo("-1");
		assertThat(bucketTokens(b)).isEqualByComparingTo("4");
	}

	// ---- many pending transactions ----

	/** What the fake Payphone server saw: when (the hand-moved clock) and for which client reference. */
	private record Query(Instant at, String ref) {
	}

	@Test
	void sixtyPendingTransactionsNeverExceedTheBudgetInAnySlidingWindowAndAreServedOldestFirst() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 60);
		Map<String, Long> idByRef = new HashMap<>();
		for (Long id : ids) {
			idByRef.put(clientRefOf(id), id);
		}
		List<Query> queries = new CopyOnWriteArrayList<>();
		PAYPHONE.sale = r -> {
			queries.add(new Query(clock.instant(), refOfPath(r.path())));
			return Reply.status(404);
		};
		Long last = ids.get(59);
		String lastRef = clientRefOf(last);
		int approvedAt = -1;

		for (int second = 1; second <= 600; second++) {
			if (second == 300) {
				// The customer of the youngest transaction pays; its status must be found while the others still wait.
				PAYPHONE.sale = r -> {
					queries.add(new Query(clock.instant(), refOfPath(r.path())));
					return refOfPath(r.path()).equals(lastRef)
							? Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":77}")
							: Reply.status(404);
				};
			}
			drainWorkerAt(t0.plusSeconds(second));
			if (approvedAt < 0 && "APPROVED".equals(statusOfId(last))) {
				approvedAt = second;
			}
		}

		// Never more than the burst plus one minute of refill in any 60 s window (5 + 25 = 30: Payphone's own limit).
		int allowed = StatusBucket.BURST + 25;		for (Query q : queries) {
			long inWindow = queries.stream().filter(o -> !o.at().isBefore(q.at()) && o.at().isBefore(q.at().plusSeconds(60)))
					.count();
			assertThat(inWindow).as("provider GETs in [%s, +60 s)", q.at()).isLessThanOrEqualTo(allowed);
		}
		assertThat(queries.size()).as("over 600 s: the burst once plus 25 per minute at most")
				.isLessThanOrEqualTo(StatusBucket.BURST + 25 * 10 + 1);
		assertThat(queries.size()).as("and the budget is actually used, not wasted").isGreaterThan(150);
		// Every transaction was checked, the first checks in creation order (oldest first).
		List<String> firstChecks = new ArrayList<>();
		for (Query q : queries) {
			if (!firstChecks.contains(q.ref())) {
				firstChecks.add(q.ref());
			}
		}
		assertThat(firstChecks).as("all 60 were served").hasSize(60);
		assertThat(firstChecks).as("oldest first").containsExactlyElementsOf(ids.stream().map(this::clientRefOf).toList());
		Instant lastFirstCheck = queries.stream().filter(q -> q.ref().equals(firstChecks.get(59))).findFirst().orElseThrow().at();
		assertThat(Duration.between(t0, lastFirstCheck)).as("everyone is served within about 60 refill intervals")
				.isLessThan(Duration.ofSeconds(170));
		// Eventually every transaction is checked again: the paid one is found while the others still wait.
		assertThat(approvedAt).as("the paid transaction was approved").isPositive();
		assertThat(approvedAt - 300).as("found within one round of the queue").isLessThanOrEqualTo(200);
		assertThat(statusOfId(last)).isEqualTo("APPROVED");
		for (Long id : ids.subList(0, 59)) {
			assertThat(statusOfId(id)).as("tx " + id).isEqualTo("AWAITING_PAYMENT");
			assertThat(jobStatus("VERIFY", id)).isEqualTo("PENDING");
		}
		for (String ref : idByRef.keySet()) {
			assertThat(queries.stream().filter(q -> q.ref().equals(ref)).count()).as(ref).isGreaterThanOrEqualTo(2);
		}
	}

	// ---- the on-demand check ----

	private JsonNode pollResult(Seeded s) throws Exception {
		return resultOf(s);
	}

	@Test
	void anOnDemandCheckTakesATokenWhenOneIsAvailable() throws Exception {
		Merchant m = payphoneMerchant();
		Paid p = payOnce(m);
		PAYPHONE.requests.clear();

		JsonNode r = pollResult(p.seeded());

		assertThat(r.get("paymentStatus").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(bucketTokens(m)).as("the row is created full on first use and one token was spent").isEqualByComparingTo("4");
	}

	@Test
	void anOnDemandCheckWithAnEmptyBucketIsSkippedSilently() throws Exception {
		Merchant m = payphoneMerchant();
		Paid p = payOnce(m);
		setBucket(m, "0", clock.instant());
		PAYPHONE.requests.clear();

		JsonNode r = pollResult(p.seeded());

		assertThat(PAYPHONE.saleRequests()).as("no provider call").isEmpty();
		assertThat(r.get("paymentStatus").asString()).as("the answer is unchanged, no error").isEqualTo("AWAITING_PAYMENT");
		assertThat(names(r)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action", "phase");
		assertThat(r.get("action").get("url").asString()).isEqualTo("https://payp.page.link/aYu55");
		assertThat(statusOfId(transactionIdOf(p.seeded()))).isEqualTo("AWAITING_PAYMENT");
		assertThat(bucketTokens(m)).as("a skipped check never goes into debt").isEqualByComparingTo("0");
	}

	@Test
	void skippedOnDemandChecksNeverDeepenTheDebtOfTheBucket() throws Exception {
		Merchant m = payphoneMerchant();
		Paid p = payOnce(m);
		Instant t = clock.instant();
		setBucket(m, "-2", t);
		PAYPHONE.requests.clear();

		pollResult(p.seeded());
		assertThat(bucketTokens(m)).isEqualByComparingTo("-2");
		clock.set(t.plusSeconds(3));
		pollResult(p.seeded());
		assertThat(bucketTokens(m)).as("refilled 1.25 in 3 s, nothing drawn").isEqualByComparingTo("-0.75");
		clock.set(t.plusSeconds(6));
		pollResult(p.seeded());
		assertThat(bucketTokens(m)).isEqualByComparingTo("0.5");
		assertThat(PAYPHONE.saleRequests()).as("still no call").isEmpty();

		clock.set(t.plusSeconds(9));
		pollResult(p.seeded());

		assertThat(PAYPHONE.saleRequests()).as("the bucket got a token back").hasSize(1);
		assertThat(bucketTokens(m)).isEqualByComparingTo("0.75");
	}

	@Test
	void anOnDemandPollThrottledByTheTransactionIntervalSpendsNoToken() throws Exception {
		Merchant m = payphoneMerchant();
		Paid p = payOnce(m);
		PAYPHONE.requests.clear();

		pollResult(p.seeded());
		pollResult(p.seeded());
		pollResult(p.seeded());

		assertThat(PAYPHONE.saleRequests()).as("one check in the 3 s interval").hasSize(1);
		assertThat(bucketTokens(m)).isEqualByComparingTo("4");
	}

	@Test
	void theOnDemandCheckNeverTakesTheTokenOfAReservedVerifyJob() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 7);
		Paid onDemand = payOnce(m);
		Instant due = t0.plusSeconds(5);
		drainWorkerAt(due);
		assertThat(bucketTokens(m)).as("5 granted, 3 promised").isEqualByComparingTo("-3");
		PAYPHONE.requests.clear();

		clock.set(due.plusSeconds(1));
		pollResult(onDemand.seeded());

		assertThat(PAYPHONE.saleRequests()).as("promised tokens are not for sale").isEmpty();
		assertThat(ids).hasSize(7);
	}

	// ---- adapters without a budget, and a second provider ----

	@Test
	void anAdapterThatDeclaresNoStatusBudgetKeepsTodaysBehaviourAndTouchesNoRow() throws Exception {
		Merchant m = fakeLinkMerchant();
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 20);

		drainWorkerAt(t0.plusSeconds(5));

		assertThat(linkAdapter.queries).as("all 20 checks, whatever the burst").hasSize(20);
		for (Long id : ids) {
			assertThat(verifyJob(id).getAttempts()).isEqualTo(1);
		}
		assertThat(rateStateRows(m)).as("no state row for an unlimited adapter").isZero();
		Paid extra = payOnce(m);
		clock.advance(Duration.ofSeconds(30));
		JsonNode result = resultOf(extra.seeded());
		assertThat(result.get("paymentStatus").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(linkAdapter.queries).as("the on-demand check ran too").hasSize(21);
		assertThat(rateStateRows(m)).isZero();
	}

	@Test
	void anyAdapterThatDeclaresAStatusBudgetGetsItFromTheSharedCode() throws Exception {
		Merchant m = fakeLinkMerchant();
		linkAdapter.limits = new GatewayRateLimits(0, 3, null);
		Instant t0 = clock.instant();
		List<Long> ids = linkedTxs(m, 5);
		Instant due = t0.plusSeconds(5);

		drainWorkerAt(due);

		assertThat(linkAdapter.queries).as("burst = min(5, 3 per minute) = 3").hasSize(3);
		assertThat(verifyJob(ids.get(3)).getNextAttemptAt()).as("3 per minute: a token every 20 s").isEqualTo(due.plusSeconds(20));
		assertThat(verifyJob(ids.get(4)).getNextAttemptAt()).isEqualTo(due.plusSeconds(40));
		assertThat(bucketTokens(m)).isEqualByComparingTo("-2");
	}
}
