package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.adapter.ProviderRateLimitedException;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.LinkInitiationJobHandler;
import com.kodicia.billing.transactions.service.LinkPaymentVerifier;
import com.kodicia.billing.transactions.service.PaymentVerifyJobHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Payphone's own rate limit (HTTP 429) over the real stack with the fake server and a hand-moved clock (6 links per minute: a
 * slot every 10 s; status budget 25 per minute with a burst of 5). A 429 is transient everywhere and never finalizes a
 * transaction by itself: the creation job backs off 30 s, 60 s, 120 s, ... (at most 5 minutes) and the estimate follows its new
 * slot; a synchronous creation answered 429 is queued instead of failed; a status query answered 429 is retried after 30 s and
 * ignored by the on-demand check. Only fixed texts are ever stored, logged or answered.
 */
public class PayphoneRateLimitTest extends QueueTestSupport {

	static final String INITIATE = LinkInitiationJobHandler.TYPE;
	static final String BODY_SECRET = "provider-body-secret-" + TOKEN;
	static final Reply TOO_MANY = new Reply(429, "{\"message\":\"Too many requests " + BODY_SECRET + " " + STORE + "\"}");

	@Autowired
	OutboxJobRepository jobs;

	private Instant plus(Instant t, long seconds) {
		return t.plusSeconds(seconds);
	}

	private void creationAnswers(Reply reply) {
		PAYPHONE.createLink = r -> {
			linkCreations.add(clock.instant());
			return reply;
		};
	}

	private OutboxJob job(String type, Long id) {
		sync();
		return jobs.findByTypeAndAggregateId(type, id).orElseThrow();
	}

	/** Everything stored or answered about the transaction that could carry provider text. */
	private String visibleText(Long id) {
		sync();
		List<String> parts = new ArrayList<>();
		parts.addAll(jdbc.queryForList("select coalesce(last_error, '') from outbox_jobs", String.class));
		parts.addAll(jdbc.queryForList(
				"select coalesce(reason_code, '') || coalesce(provider_status, '') from transaction_events where transaction_id = ?",
				String.class, id));
		parts.add(capturedLogs());
		return String.join("|", parts);
	}

	// ---- link creation in the INITIATE_LINK job ----

	@Test
	void aRateLimitedCreationInTheJobKeepsTheTransactionQueuedAndBacksOffThirtyThenSixtySeconds() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		Instant jobDeadline = job(INITIATE, id).getDeadlineAt();
		linkCreations.clear();
		creationAnswers(TOO_MANY);

		runWorkerAt(plus(t0, 10));

		assertThat(linkCreations).containsExactly(plus(t0, 10));
		assertThat(statusOfId(id)).as("still queued: a rate limit never finalizes").isEqualTo("QUEUED");
		assertThat(linkSlotOf(id)).as("the new slot: now + 30 s").isEqualTo(plus(t0, 40));
		assertThat(nextLinkSlotOf(m)).as("later pays queue behind the retry").isEqualTo(plus(t0, 50));
		OutboxJob first = job(INITIATE, id);
		assertThat(first.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(first.getNextAttemptAt()).isEqualTo(plus(t0, 40));
		assertThat(first.getLastError()).isEqualTo(LinkInitiationJobHandler.RATE_LIMITED_REASON);
		assertThat(first.getDeadlineAt()).as("the deadline is unchanged").isEqualTo(jobDeadline);
		JsonNode estimate = resultOf(queued.seeded());
		assertThat(estimate.get("phase").asString()).isEqualTo("QUEUED");
		assertThat(estimate.get("queue").get("position").asInt()).isEqualTo(1);
		assertThat(estimate.get("queue").get("estimatedWaitSeconds").asLong()).as("recomputed from the new slot").isEqualTo(30);
		assertThat(eventRows(id)).as("no event for a rate limit").containsExactly("CREATED|-|WIDGET|->PENDING",
				"LINK_QUEUED|-|WIDGET|PENDING>QUEUED");
		assertThat(jobCount("WEBHOOK", id)).isZero();

		runWorkerAt(plus(t0, 39));
		assertThat(linkCreations).as("not before the retry time").hasSize(1);

		runWorkerAt(plus(t0, 40));
		assertThat(linkCreations).containsExactly(plus(t0, 10), plus(t0, 40));
		assertThat(statusOfId(id)).isEqualTo("QUEUED");
		assertThat(linkSlotOf(id)).as("the second step: 60 s").isEqualTo(plus(t0, 100));
		assertThat(job(INITIATE, id).getNextAttemptAt()).isEqualTo(plus(t0, 100));
		assertThat(nextLinkSlotOf(m)).isEqualTo(plus(t0, 110));
		assertThat(resultOf(queued.seeded()).get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(60);

		creationAnswers(Reply.ok("https://payp.page.link/aYu55"));
		runWorkerAt(plus(t0, 100));

		assertThat(linkCreations).containsExactly(plus(t0, 10), plus(t0, 40), plus(t0, 100));
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED",
				"LINK_CREATED|-|WORKER|QUEUED>AWAITING_PAYMENT");
		assertThat(instantOf("select payment_expires_at from transactions where id = ?", id))
				.as("the TTL starts when the link is finally created").isEqualTo(plus(t0, 100).plus(Duration.ofHours(1)));
		assertThat(job(INITIATE, id).getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(jobCount("WEBHOOK", id)).isZero();
		JsonNode ready = resultOf(queued.seeded());
		assertThat(ready.get("phase").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(ready.has("queue")).isFalse();
		assertThat(visibleText(id)).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("provider-body-secret")
				.doesNotContain("Too many requests");
	}

	@Test
	void newPaysQueueBehindARescheduledRetryAndTheEstimateCountsIt() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		creationAnswers(TOO_MANY);
		runWorkerAt(plus(t0, 10));
		assertThat(linkSlotOf(transactionIdOf(queued.seeded()))).isEqualTo(plus(t0, 40));

		clock.set(plus(t0, 25));
		Paid later = payOnce(m);

		assertThat(later.status()).isEqualTo(200);
		assertThat(later.body().get("phase").asString()).isEqualTo("QUEUED");
		assertThat(later.body().get("queue").get("position").asInt()).as("behind the retried one").isEqualTo(2);
		assertThat(later.body().get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(25);
		assertThat(linkSlotOf(transactionIdOf(later.seeded()))).isEqualTo(plus(t0, 50));
		assertThat(nextLinkSlotOf(m)).isEqualTo(plus(t0, 60));
	}

	@Test
	void aDeadlineDuringRepeatedRateLimitsFinalizesThroughTheSharedRuleAndTheBackoffIsCapped() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		linkCreations.clear();
		creationAnswers(TOO_MANY);

		Instant at = plus(t0, 10);
		for (int i = 0; i < 80; i++) {
			runWorkerAt(at);
			OutboxJob initiate = job(INITIATE, id);
			if (initiate.getStatus() != OutboxStatus.PENDING) {
				break;
			}
			at = initiate.getNextAttemptAt();
			assertThat(statusOfId(id)).as("a rate limit never finalizes, attempt " + i).isEqualTo("QUEUED");
		}

		assertThat(statusOfId(id)).isEqualTo("FAILED");
		List<String> events = eventRows(id);
		assertThat(events).hasSize(3);
		assertThat(events.get(2)).startsWith("LINK_FAILED|LINK_CREATION_FAILED|").endsWith("|QUEUED>FAILED");
		assertThat(jobCount("WEBHOOK", id)).as("one failure webhook").isEqualTo(1);
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", id).orElseThrow().getPayload()).containsEntry("type",
				"transaction.failed");
		String queuedRef = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
		assertThat(PAYPHONE.saleRequests()).as("only the first, linked transaction is ever queried: a queued one has no link")
				.isNotEmpty().noneMatch(r -> r.path().endsWith("/" + queuedRef));
		List<Long> gaps = new ArrayList<>();
		for (int i = 1; i < linkCreations.size(); i++) {
			gaps.add(Duration.between(linkCreations.get(i - 1), linkCreations.get(i)).toSeconds());
		}
		assertThat(gaps).as("30, 60, 120, 240 s and then capped at 5 minutes").startsWith(30L, 60L, 120L, 240L, 300L, 300L);
		assertThat(gaps).allMatch(g -> g <= 300);
		Instant lastAttempt = linkCreations.get(linkCreations.size() - 1);
		assertThat(lastAttempt).as("the retries end at the job deadline, counted from the slot")
				.isBeforeOrEqualTo(plus(t0, 10).plus(Duration.ofHours(1)).plus(PaymentVerifyJobHandler.GRACE)
						.plus(PaymentVerifyJobHandler.DEADLINE_SLACK));
		JsonNode result = resultOf(queued.seeded());
		assertThat(result.get("paymentStatus").asString()).isEqualTo("FAILED");
		assertThat(visibleText(id)).doesNotContain(TOKEN).doesNotContain("provider-body-secret");
	}

	@Test
	void aProviderRateLimitIsLoggedOncePerWindowWithoutAnyProviderTextOrSecret() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		creationAnswers(TOO_MANY);

		runWorkerAt(plus(t0, 10));
		runWorkerAt(plus(t0, 40));
		runWorkerAt(plus(t0, 100));

		List<String> rateLimitLines = capturedLogs().lines().filter(l -> l.toLowerCase().contains("rate limit")).toList();
		assertThat(rateLimitLines).as("t0+10 logs, t0+40 is inside the window, t0+100 logs again").hasSize(2);
		assertThat(rateLimitLines.get(1)).contains("1 similar");
		assertThat(capturedLogs()).doesNotContain("creation failed");
		assertThat(visibleText(id)).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("provider-body-secret")
				.doesNotContain("Too many").doesNotContain("127.0.0.1").doesNotContain("api/Links");
		assertThat(capturedLogs()).doesNotContain(PAYPHONE.baseUrl());
	}

	@Test
	void aProviderErrorThatIsNotARateLimitStillFailsTheQueuedTransactionAtOnce() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		PAYPHONE.createLink = r -> new Reply(500, "{\"message\":\"boom " + TOKEN + "\"}");

		runWorkerAt(plus(t0, 10));

		assertThat(statusOfId(id)).isEqualTo("FAILED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED",
				"LINK_FAILED|LINK_CREATION_FAILED|WORKER|QUEUED>FAILED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
		assertThat(job(INITIATE, id).getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(capturedLogs()).doesNotContain(TOKEN).doesNotContain("boom");
	}

	// ---- synchronous link creation at pay time ----

	@Test
	void aSynchronousRateLimitQueuesThePaymentInsteadOfFailingIt() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		creationAnswers(TOO_MANY);

		Paid p = payOnce(m);

		assertThat(p.status()).as("not a 502").isEqualTo(200);
		assertThat(p.retryAfter()).isNull();
		assertThat(names(p.body())).containsExactlyInAnyOrder("transactionPublicId", "status", "phase", "queue");
		assertThat(p.body().get("status").asString()).isEqualTo("PENDING");
		assertThat(p.body().get("phase").asString()).isEqualTo("QUEUED");
		assertThat(p.body().get("queue").get("position").asInt()).isEqualTo(1);
		assertThat(p.body().get("queue").get("estimatedWaitSeconds").asLong()).as("the first backoff step").isEqualTo(30);
		assertThat(p.raw()).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("provider-body-secret");
		Long id = transactionIdOf(p.seeded());
		assertThat(statusOfId(id)).isEqualTo("QUEUED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED");
		assertThat(linkSlotOf(id)).isEqualTo(plus(t0, 30));
		assertThat(nextLinkSlotOf(m)).as("the slot was taken from the gateway queue (the pay's own slot t0 was spent)")
				.isEqualTo(plus(t0, 40));
		OutboxJob initiate = job(INITIATE, id);
		assertThat(initiate.getNextAttemptAt()).isEqualTo(plus(t0, 30));
		assertThat(initiate.getDeadlineAt()).as("counted from the new slot, like every queued transaction")
				.isEqualTo(plus(t0, 30).plus(Duration.ofHours(1)).plus(PaymentVerifyJobHandler.GRACE)
						.plus(PaymentVerifyJobHandler.DEADLINE_SLACK));
		assertThat(((Number) initiate.getPayload().get(LinkInitiationJobHandler.RATE_LIMITED_BEFORE)).intValue())
				.as("one rate limit already happened: the next backoff step is 60 s").isEqualTo(1);
		assertThat(job("VERIFY", id).getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(jdbc.queryForObject("select payment_url from transactions where id = ?", String.class, id)).isNull();
		assertThat(jdbc.queryForObject("select status from checkout_sessions where id = ?", String.class,
				p.seeded().session().getId())).isEqualTo("COMPLETED");
		assertThat(jobCount("WEBHOOK", id)).isZero();
		assertThat(PAYPHONE.linkRequests()).hasSize(1);

		// The job then creates the link once Payphone accepts it.
		creationAnswers(Reply.ok("https://payp.page.link/aYu55"));
		runWorkerAt(plus(t0, 30));
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED",
				"LINK_CREATED|-|WORKER|QUEUED>AWAITING_PAYMENT");
		assertThat(resultOf(p.seeded()).get("action").get("url").asString()).isEqualTo("https://payp.page.link/aYu55");
	}

	@Test
	void aRateLimitAfterASynchronousRateLimitUsesTheSecondBackoffStep() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		creationAnswers(TOO_MANY);
		Paid p = payOnce(m);
		Long id = transactionIdOf(p.seeded());

		runWorkerAt(plus(t0, 30));

		assertThat(statusOfId(id)).isEqualTo("QUEUED");
		assertThat(linkSlotOf(id)).as("30 s (the pay) and then 60 s").isEqualTo(plus(t0, 90));
		assertThat(job(INITIATE, id).getNextAttemptAt()).isEqualTo(plus(t0, 90));
	}

	@Test
	void aSynchronousFailureThatIsNotARateLimitStillAnswers502AndFailsTheTransaction() throws Exception {
		Merchant m = payphoneMerchant();
		PAYPHONE.createLink = r -> new Reply(503, "{\"message\":\"down " + TOKEN + "\"}");

		Paid p = payOnce(m);

		assertThat(p.status()).isEqualTo(502);
		assertThat(p.retryAfter()).isNotNull();
		Long id = transactionIdOf(p.seeded());
		assertThat(statusOfId(id)).isEqualTo("FAILED");
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING",
				"LINK_FAILED|LINK_CREATION_FAILED|WIDGET|PENDING>FAILED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
		assertThat(jobCount(INITIATE, id)).isZero();
		assertThat(p.raw()).doesNotContain(TOKEN).doesNotContain("down");
	}

	// ---- status queries ----

	@Test
	void aRateLimitedStatusQueryDefersTheVerifyJobThirtySecondsWithoutFinalizingAnything() throws Exception {
		Merchant m = payphoneMerchant();
		Instant t0 = clock.instant();
		Paid p = payOnce(m);
		Long id = transactionIdOf(p.seeded());
		Instant deadline = job("VERIFY", id).getDeadlineAt();
		PAYPHONE.sale = r -> TOO_MANY;

		drainWorkerAt(plus(t0, 5));

		OutboxJob verify = job("VERIFY", id);
		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(verify.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(verify.getAttempts()).as("not a failed attempt").isZero();
		assertThat(verify.getNextAttemptAt()).isEqualTo(plus(t0, 35));
		assertThat(verify.getLastError()).isEqualTo(LinkPaymentVerifier.Result.RATE_LIMITED.reason());
		assertThat(verify.getDeadlineAt()).as("the deadline is unchanged").isEqualTo(deadline);
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(eventRows(id)).hasSize(2);
		assertThat(jobCount("WEBHOOK", id)).isZero();
		assertThat(bucketTokens(m)).as("the local bucket is emptied for a while: 30 s of refill in debt")
				.isEqualByComparingTo("-12.5");
		assertThat(visibleText(id)).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("provider-body-secret");

		// 30 s later the debt is repaid; the next check takes a token as any other.
		PAYPHONE.sale = r -> Reply.status(404);
		drainWorkerAt(plus(t0, 35));
		assertThat(PAYPHONE.saleRequests()).as("no token yet: the check is promised for later").hasSize(1);
		assertThat(job("VERIFY", id).getNextAttemptAt()).isEqualTo(plus(t0, 35).plusMillis(2400));
		assertThat(job("VERIFY", id).getLastError()).isEqualTo(LinkPaymentVerifier.Result.BUDGET_RESERVED.reason());
		drainWorkerAt(plus(t0, 35).plusMillis(2400));
		assertThat(PAYPHONE.saleRequests()).hasSize(2);
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
	}

	@Test
	void anOnDemandCheckIgnoresAProviderRateLimitAndTheNextOnesWaitForTheBucket() throws Exception {
		Merchant m = payphoneMerchant();
		Paid p = payOnce(m);
		Long id = transactionIdOf(p.seeded());
		PAYPHONE.sale = r -> TOO_MANY;

		JsonNode r = resultOf(p.seeded());

		assertThat(r.get("paymentStatus").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(r.get("action").get("url").asString()).isEqualTo("https://payp.page.link/aYu55");
		assertThat(names(r)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action", "phase");
		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(eventRows(id)).hasSize(2);
		assertThat(bucketTokens(m)).isEqualByComparingTo("-12.5");

		clock.advance(Duration.ofSeconds(3));
		resultOf(p.seeded());
		assertThat(PAYPHONE.saleRequests()).as("the bucket is in debt: no call").hasSize(1);
		assertThat(visibleText(id)).doesNotContain(TOKEN).doesNotContain("provider-body-secret");
	}

	// ---- any adapter, not only Payphone ----

	@Test
	void anyAdapterMayRaiseTheSharedSignalOnLinkCreationWithoutAnyBudget() throws Exception {
		Merchant m = fakeLinkMerchant();
		Instant t0 = clock.instant();
		linkAdapter.initiation = r -> {
			throw new ProviderRateLimitedException();
		};

		Paid p = payOnce(m);

		assertThat(p.status()).isEqualTo(200);
		assertThat(p.body().get("phase").asString()).isEqualTo("QUEUED");
		assertThat(p.body().get("queue").get("estimatedWaitSeconds").asLong()).isEqualTo(30);
		Long id = transactionIdOf(p.seeded());
		assertThat(statusOfId(id)).isEqualTo("QUEUED");
		assertThat(linkSlotOf(id)).isEqualTo(plus(t0, 30));
		assertThat(rateStateRows(m)).as("an adapter without a budget keeps no state row").isZero();
		assertThat(eventRows(id)).containsExactly("CREATED|-|WIDGET|->PENDING", "LINK_QUEUED|-|WIDGET|PENDING>QUEUED");

		linkAdapter.initiation = r -> new InitiationResult("https://payp.page.link/fake", clock.instant().plus(Duration.ofHours(1)),
				null);
		runWorkerAt(plus(t0, 30));
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(rateStateRows(m)).isZero();
	}

	@Test
	void anyAdapterMayRaiseTheSharedSignalOnAStatusQuery() throws Exception {
		Merchant m = fakeLinkMerchant();
		Instant t0 = clock.instant();
		Paid p = payOnce(m);
		Long id = transactionIdOf(p.seeded());
		linkAdapter.lookup = q -> {
			throw new ProviderRateLimitedException();
		};

		drainWorkerAt(plus(t0, 5));

		OutboxJob verify = job("VERIFY", id);
		assertThat(linkAdapter.queries).hasSize(1);
		assertThat(verify.getAttempts()).isZero();
		assertThat(verify.getNextAttemptAt()).isEqualTo(plus(t0, 35));
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");
		assertThat(rateStateRows(m)).as("no budget declared: nothing to empty").isZero();
		assertThat(eventRows(id)).hasSize(2);
	}
}
