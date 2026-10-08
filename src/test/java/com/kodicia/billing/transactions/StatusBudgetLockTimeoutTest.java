package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.service.LinkPaymentVerifier;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The wait for the gateway's rate state row is bounded by the same lock timeout as the pay's (500 ms here). The status-query
 * budget never fails anything for it: a VERIFY job is deferred a few seconds (no provider call, no failed attempt) and an
 * on-demand check is skipped (the result endpoint still answers, unchanged).
 */
@TestPropertySource(properties = "kodicia.limits.lock-timeout-ms=500")
public class StatusBudgetLockTimeoutTest extends QueueCommittedSupport {

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	OutboxJobRepository jobs;

	private record Holder(ExecutorService pool, CountDownLatch release, Future<?> task) {

		void releaseAndWait() throws Exception {
			release.countDown();
			task.get(10, TimeUnit.SECONDS);
			pool.shutdown();
		}
	}

	private Holder holdRateStateRow(Long gatewayId) throws Exception {
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		Future<?> task = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
			jdbc.queryForList("select tenant_gateway_id from gateway_rate_state where tenant_gateway_id = ? for update",
					gatewayId);
			locked.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
		return new Holder(pool, release, task);
	}

	@Test
	void aVerifyJobThatCannotGetTheRowInTimeIsDeferredNotFailedAndCallsNoProvider() throws Exception {
		Merchant m = committedPayphone();
		Instant t0 = clock.instant();
		Paid p = payOnce(m);
		Long id = transactionIdOf(p.seeded());
		assertThat(rateStateRows(m)).as("the pay created the row").isEqualTo(1);
		PAYPHONE.requests.clear();
		Holder holder = holdRateStateRow(m.tenantGateway().getId());

		long started = System.nanoTime();
		try {
			drainWorkerAt(t0.plusSeconds(5));
		}
		finally {
			holder.releaseAndWait();
		}
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

		assertThat(elapsedMs).as("bounded wait").isLessThan(8000);
		assertThat(PAYPHONE.saleRequests()).isEmpty();
		OutboxJob job = jobs.findByTypeAndAggregateId("VERIFY", id).orElseThrow();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).as("not a failed attempt").isZero();
		assertThat(job.getLastError()).isEqualTo(LinkPaymentVerifier.Result.BUDGET_BUSY.reason());
		assertThat(job.getNextAttemptAt()).isEqualTo(t0.plusSeconds(5).plusSeconds(5));
		assertThat(statusOfId(id)).isEqualTo("AWAITING_PAYMENT");

		// Once the row is free the very same job checks normally.
		drainWorkerAt(t0.plusSeconds(10));
		assertThat(PAYPHONE.saleRequests()).hasSize(1);
	}

	@Test
	void anOnDemandCheckThatCannotGetTheRowInTimeIsSkippedAndTheResultStillAnswers() throws Exception {
		Merchant m = committedPayphone();
		Paid p = payOnce(m);
		PAYPHONE.requests.clear();
		Holder holder = holdRateStateRow(m.tenantGateway().getId());

		long started = System.nanoTime();
		JsonNode result;
		try {
			result = resultOf(p.seeded());
		}
		finally {
			holder.releaseAndWait();
		}
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

		assertThat(elapsedMs).as("bounded wait").isLessThan(8000);
		assertThat(result.get("paymentStatus").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(result.get("action").get("url").asString()).isEqualTo("https://payp.page.link/aYu55");
		assertThat(PAYPHONE.saleRequests()).isEmpty();
	}
}
