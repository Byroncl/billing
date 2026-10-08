package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.ChargeJobHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The CHARGE job handler: gateway outcomes, transient errors, the doubtful path and the idempotency key. */
public class ChargeJobHandlerTest extends TransactionsTestSupport {

	@Autowired
	ChargeJobHandler handler;
	@Autowired
	FakeGatewayAdapter adapter;

	@BeforeEach
	void reset() {
		adapter.reset();
	}

	private Transaction pendingTransaction(Merchant m) {
		return seedTransaction(m, "ext-1", "15.00", TransactionStatus.PENDING, Instant.now());
	}

	/** A job for the transaction that has already failed {@code failures} times. */
	private OutboxJob job(Transaction t, int failures) {
		Instant now = Instant.now();
		OutboxJob job = OutboxJob.create(ChargeJobHandler.TYPE, t.getId(), null, 8, now);
		for (int i = 0; i < failures; i++) {
			job.claim(now);
			job.recordFailure(now, "earlier failure", Duration.ofSeconds(1));
		}
		return job;
	}

	/** A job recovered from a stale lock: attempts unchanged, flagged doubtful. */
	private OutboxJob staleJob(Transaction t) {
		OutboxJob job = job(t, 0);
		job.claim(Instant.now());
		job.requeueStale(Instant.now());
		return job;
	}

	@Test
	void typeIsCharge() {
		assertThat(handler.type()).isEqualTo("CHARGE");
	}

	@Test
	void approvedIsAppliedWithReferenceAndFinal() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.behaviour = r -> ChargeResult.approved("gw-1");
		JobOutcome outcome = handler.handle(job(t, 0));
		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(t.getGatewayReference()).isEqualTo("gw-1");
		assertThat(adapter.calls).hasSize(1);
		assertThat(adapter.queries).as("first attempt is not doubtful").isEmpty();
	}

	@Test
	void declinedAndFailedAreFinalAndNotRetried() {
		Merchant m = merchantWithAdapter();
		Transaction declined = pendingTransaction(m);
		adapter.behaviour = r -> ChargeResult.declined("d-1");
		assertThat(handler.handle(job(declined, 0)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(declined.getStatus()).isEqualTo(TransactionStatus.DECLINED);

		Transaction failed = pendingTransaction(m);
		adapter.behaviour = r -> ChargeResult.failed(null);
		assertThat(handler.handle(job(failed, 0)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(failed.getStatus()).isEqualTo(TransactionStatus.FAILED);
	}

	@Test
	void gatewayReferenceIsTruncatedTo100() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.behaviour = r -> ChargeResult.approved("r".repeat(150));
		handler.handle(job(t, 0));
		assertThat(t.getGatewayReference()).hasSize(100);
	}

	@Test
	void chargeRequestCarriesTheStableIdempotencyKeyAndRedactsCredentials() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		handler.handle(job(t, 0));
		var request = adapter.calls.get(0);
		assertThat(request.idempotencyKey()).isEqualTo(t.getPublicId().toString());
		assertThat(request.transactionPublicId()).isEqualTo(t.getPublicId());
		assertThat(request.amount()).isEqualByComparingTo("15.00");
		assertThat(request.currency()).isEqualTo("USD");
		assertThat(request.externalId()).isEqualTo("ext-1");
		assertThat(request.credentials()).contains("gw-secret");
		assertThat(request.toString()).doesNotContain("gw-secret");
	}

	@Test
	void credentialsEncryptedWithAnUnknownKeyIdRetryWithAFixedReasonAndNeverCallTheGateway() {
		Merchant m = merchantWithAdapter();
		m.tenantGateway().replaceCredentials(
				com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("{\"apiKey\":\"SENTINELUNKNOWN\"}"));
		tenantGateways.saveAndFlush(m.tenantGateway());
		Transaction t = pendingTransaction(m);

		JobOutcome outcome = handler.handle(job(t, 0));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.reason()).isEqualTo("Gateway credentials unavailable");
		assertThat(adapter.calls).isEmpty();
		assertThat(adapter.queries).isEmpty();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
	}

	@Test
	void adapterExceptionIsTransientAndLeavesTheTransactionPending() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.behaviour = r -> {
			throw new IllegalStateException("boom-secret-detail gw-secret");
		};
		JobOutcome outcome = handler.handle(job(t, 0));
		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.reason()).doesNotContain("boom-secret-detail").doesNotContain("gw-secret");
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
	}

	@Test
	void nullResultIsTransient() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.behaviour = r -> null;
		assertThat(handler.handle(job(t, 0)).kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
	}

	@Test
	void noRegisteredAdapterSkipsAndKeepsPending() {
		Transaction t = pendingTransaction(merchant());
		assertThat(handler.handle(job(t, 0)).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
		assertThat(adapter.calls).isEmpty();
	}

	@Test
	void alreadySettledTransactionIsDoneWithoutCharging() {
		Merchant m = merchantWithAdapter();
		Transaction t = seedTransaction(m, "ext-2", "5.00", TransactionStatus.APPROVED, Instant.now());
		assertThat(handler.handle(job(t, 2)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(adapter.calls).isEmpty();
		assertThat(adapter.queries).isEmpty();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}

	@Test
	void missingTransactionIsSkipped() {
		OutboxJob job = OutboxJob.create(ChargeJobHandler.TYPE, 987654321L, null, 8, Instant.now());
		assertThat(handler.handle(job).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
	}

	@Test
	void doubtfulAfterEarlierAttemptsQueriesFirstAndNeverChargesTwiceWhenTerminal() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.lookup = q -> Optional.of(ChargeResult.approved("already-charged"));
		JobOutcome outcome = handler.handle(job(t, 1));
		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(adapter.events).containsExactly("query");
		assertThat(adapter.calls).isEmpty();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(t.getGatewayReference()).isEqualTo("already-charged");
		assertThat(adapter.queries.get(0).idempotencyKey()).isEqualTo(t.getPublicId().toString());
		assertThat(adapter.queries.get(0).credentials()).contains("gw-secret");
		assertThat(adapter.queries.get(0).toString()).doesNotContain("gw-secret");
	}

	@Test
	void jobRecoveredFromAStaleLockIsDoubtfulEvenOnTheFirstAttempt() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.lookup = q -> Optional.of(ChargeResult.declined("d-9"));
		assertThat(handler.handle(staleJob(t)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(adapter.events).containsExactly("query");
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.DECLINED);
	}

	@Test
	void doubtfulWithNothingKnownChargesWithTheSameKey() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		JobOutcome outcome = handler.handle(job(t, 1));
		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(adapter.events).containsExactly("query", "charge");
		assertThat(adapter.calls.get(0).idempotencyKey()).isEqualTo(adapter.queries.get(0).idempotencyKey());
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}

	@Test
	void failingLookupRetriesInsteadOfRiskingADoubleCharge() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.lookup = q -> {
			throw new IllegalStateException("lookup down");
		};
		assertThat(handler.handle(job(t, 1)).kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(adapter.calls).isEmpty();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
	}

	@Test
	void idempotencyKeyIsStableAcrossRetries() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		adapter.behaviour = r -> {
			throw new IllegalStateException("down");
		};
		for (int attempt = 0; attempt < 3; attempt++) {
			assertThat(handler.handle(job(t, attempt)).kind()).isEqualTo(JobOutcome.Kind.RETRY);
		}
		assertThat(adapter.calls).hasSize(3);
		assertThat(adapter.calls).extracting(r -> r.idempotencyKey()).containsOnly(t.getPublicId().toString());
		assertThat(adapter.queries).extracting(q -> q.idempotencyKey()).containsOnly(t.getPublicId().toString());
	}

	@Test
	void aChargeThatReachedTheGatewayBeforeACrashIsNotRepeated() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		Map<String, ChargeResult> gateway = new HashMap<>();
		// The gateway accepts the charge, then the connection drops before we read the answer.
		adapter.behaviour = r -> {
			gateway.putIfAbsent(r.idempotencyKey(), ChargeResult.approved("gw-77"));
			throw new IllegalStateException("connection reset");
		};
		adapter.lookup = q -> Optional.ofNullable(gateway.get(q.idempotencyKey()));

		assertThat(handler.handle(job(t, 0)).kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
		assertThat(handler.handle(job(t, 1)).kind()).isEqualTo(JobOutcome.Kind.DONE);

		assertThat(adapter.calls).as("exactly one charge ever reached the gateway").hasSize(1);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(t.getGatewayReference()).isEqualTo("gw-77");
	}

	@Test
	void exhaustionMarksAPendingTransactionFailedWithoutAReference() {
		Transaction t = pendingTransaction(merchantWithAdapter());
		handler.onExhausted(job(t, 7));
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.FAILED);
		assertThat(t.getGatewayReference()).isNull();
	}

	@Test
	void exhaustionNeverOverridesASettledTransaction() {
		Transaction t = seedTransaction(merchantWithAdapter(), "ext-3", "5.00", TransactionStatus.APPROVED,
				Instant.now());
		handler.onExhausted(job(t, 7));
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}
}
