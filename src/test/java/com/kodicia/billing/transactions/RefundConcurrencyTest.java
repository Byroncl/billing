package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.transactions.domain.IdempotencyKeyReusedException;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundRefusedException;
import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.TransactionLockRepository;
import com.kodicia.billing.transactions.service.RefundService.Created;
import com.kodicia.billing.transactions.service.TransactionLock;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Refunds with REAL commits and several connections (no test-managed transaction): concurrent requests can never promise more
 * than the transaction holds (the per-transaction row lock plus the in-flight reservation), a waiting request gets the bounded
 * lock timeout, and the provider is called with no transaction open and no lock held. Runs on H2 and, through the {@code Pg}
 * subclass, on PostgreSQL. At most 8 requests run at the same time: every waiter holds a pooled connection.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RefundConcurrencyTest extends RefundTestSupport {

	private static final int THREADS = 8;

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	TransactionLockRepository lockRepository;

	private final List<Merchant> merchants = new ArrayList<>();

	@BeforeEach
	void clean() {
		merchants.clear();
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("delete from outbox_jobs");
		for (Merchant m : merchants) {
			Long tenantId = m.tenant().getId();
			List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?", Long.class,
					tenantId);
			jdbc.update("delete from refunds where tenant_id = ?", tenantId);
			jdbc.update("delete from transactions where tenant_id = ?", tenantId);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
			jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from tenants where id = ?", tenantId);
			// The catalog rows too, like the other committed tests: a catalog row left behind breaks the tests that count the catalog.
			gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
		}
	}

	private Merchant bankPay() {
		Merchant m = bankPayMerchant();
		merchants.add(m);
		return m;
	}

	/** Runs the tasks on {@link #THREADS} threads, all released together; returns their results in submission order. */
	private <T> List<Object> runTogether(List<Callable<T>> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(THREADS);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<Object>> futures = new ArrayList<>();
			for (Callable<T> task : tasks) {
				futures.add(pool.submit(() -> {
					go.await();
					try {
						return task.call();
					}
					catch (Exception e) {
						return e;
					}
				}));
			}
			go.countDown();
			List<Object> results = new ArrayList<>();
			for (Future<Object> f : futures) {
				results.add(f.get(120, TimeUnit.SECONDS));
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

	private BigDecimal sumOfRefunds(Transaction t, String statusList) {
		return jdbc.queryForObject("select coalesce(sum(amount), 0) from refunds where transaction_id = ? and status in ("
				+ statusList + ")", BigDecimal.class, t.getId());
	}

	// ---- the amount can never be oversubscribed ----

	@Test
	void manyConcurrentRequestsNeverReserveMoreThanTheTransactionAmount() throws Exception {
		Merchant m = bankPay();
		Transaction t = approved(m, "100.00");
		List<Callable<Created>> tasks = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			tasks.add(() -> refunds.create(request(m, t, "10.00")));
		}

		List<Object> results = runTogether(tasks);

		long accepted = results.stream().filter(r -> r instanceof Created).count();
		assertThat(accepted).as("exactly the ten that fit").isEqualTo(10);
		results.stream().filter(r -> !(r instanceof Created)).forEach(r -> assertThat(r)
				.isInstanceOfSatisfying(RefundRefusedException.class,
						e -> assertThat(e.refusal()).isEqualTo(Refusal.AMOUNT_EXCEEDS_REFUNDABLE)));
		assertThat(sumOfRefunds(t, "'REQUESTED'")).isEqualByComparingTo("100.00");
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'REFUND'", Long.class)).isEqualTo(10L);
		assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ? "
				+ "and event_type = 'REFUND_REQUESTED'", Long.class, t.getId())).isEqualTo(10L);
	}

	@Test
	void mixedAmountsNeverAddUpToMoreThanTheTransactionAmount() throws Exception {
		Merchant m = bankPay();
		Transaction t = approved(m, "100.00");
		String[] amounts = { "7.00", "13.00", "30.00", "0.01", "45.50", "99.99", "1.00", "22.22" };
		List<Callable<Created>> tasks = new ArrayList<>();
		for (int i = 0; i < 48; i++) {
			String amount = amounts[i % amounts.length];
			tasks.add(() -> refunds.create(request(m, t, amount)));
		}

		runTogether(tasks);

		BigDecimal reserved = sumOfRefunds(t, "'REQUESTED'");
		assertThat(reserved).isLessThanOrEqualTo(new BigDecimal("100.00"));
		assertThat(reserved).as("something was accepted").isPositive();
		assertThat(refunds.refundableAmount(transactions.findById(t.getId()).orElseThrow()))
				.isEqualByComparingTo(new BigDecimal("100.00").subtract(reserved));
	}

	@Test
	void requestsRacingWithSettlementsStillNeverPassTheAmountAndTheCountsMatch() throws Exception {
		Merchant m = bankPay();
		Transaction t = approved(m, "100.00");
		for (int i = 0; i < 4; i++) {
			refunds.create(request(m, t, "10.00"));
		}
		AtomicInteger settled = new AtomicInteger();
		List<Callable<Object>> tasks = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			tasks.add(() -> refunds.create(request(m, t, "10.00")));
		}
		for (int i = 0; i < 3; i++) {
			tasks.add(() -> {
				settled.addAndGet(drain());
				return null;
			});
		}

		runTogether(tasks);
		drain();

		BigDecimal completed = sumOfRefunds(t, "'COMPLETED'");
		BigDecimal inFlight = sumOfRefunds(t, "'REQUESTED', 'PROCESSING'");
		assertThat(completed.add(inFlight)).isLessThanOrEqualTo(new BigDecimal("100.00"));
		assertThat(refundedAmountOf(t)).as("refunded_amount is exactly the sum of the completed refunds")
				.isEqualByComparingTo(completed);
		assertThat(completed).isEqualByComparingTo("100.00");
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ? "
				+ "and event_type = 'REFUND_COMPLETED'", Long.class, t.getId())).isEqualTo(10L);
	}

	@Test
	void refundsOfDifferentTransactionsDoNotWaitForEachOther() throws Exception {
		Merchant m = bankPay();
		Transaction a = approved(m, "20.00");
		Transaction b = approved(m, "20.00");
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
				lockRepository.lockById(a.getId(), 5000);
				locked.countDown();
				await(release);
			}));
			assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();

			Created other = refunds.create(request(m, b, "20.00"));

			assertThat(other.replayed()).isFalse();
			release.countDown();
			holder.get(30, TimeUnit.SECONDS);
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}
	}

	// ---- the bounded wait (503) ----

	@Test
	void aRequestThatCannotGetTheTransactionLockInTimeFailsWithTheLockTimeoutAndWritesNothing() throws Exception {
		Merchant m = bankPay();
		Transaction t = approved(m, "20.00");
		TransactionLock quick = new TransactionLock(lockRepository, 300);
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
				lockRepository.lockById(t.getId(), 5000);
				locked.countDown();
				await(release);
			}));
			assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();

			assertThatThrownBy(() -> tx.executeWithoutResult(s -> quick.acquire(t.getPublicId(), m.tenant().getId())))
					.isInstanceOf(PessimisticLockingFailureException.class);

			release.countDown();
			holder.get(30, TimeUnit.SECONDS);
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
	}

	// ---- idempotency under concurrency ----

	@Test
	void concurrentRequestsWithTheSameKeyCreateExactlyOneRefund() throws Exception {
		Merchant m = bankPay();
		Transaction t = approved(m, "100.00");
		List<Callable<Created>> tasks = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			tasks.add(() -> refunds.create(request(m, t, "10.00", "same-key")));
		}

		List<Object> results = runTogether(tasks);

		assertThat(results).allSatisfy(r -> assertThat(r).isInstanceOf(Created.class));
		assertThat(results.stream().map(r -> ((Created) r).refund().getPublicId()).distinct().count()).isEqualTo(1);
		assertThat(results.stream().filter(r -> !((Created) r).replayed()).count()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(1L);
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'REFUND'", Long.class)).isEqualTo(1L);
	}

	@Test
	void theSameKeyUsedOnTwoTransactionsAtOnceEndsWithOneRefundAndOneRefusal() throws Exception {
		Merchant m = bankPay();
		Transaction a = approved(m, "50.00");
		Transaction b = approved(m, "50.00");
		List<Callable<Created>> tasks = List.of(() -> refunds.create(request(m, a, "10.00", "race-key")),
				() -> refunds.create(request(m, b, "10.00", "race-key")));

		List<Object> results = runTogether(tasks);

		assertThat(results.stream().filter(r -> r instanceof Created).count()).isEqualTo(1);
		assertThat(results.stream().filter(r -> r instanceof IdempotencyKeyReusedException).count()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(1L);
	}

	// ---- the provider call holds no transaction and no lock ----

	@Test
	void theProviderIsCalledWithNoTransactionOpenAndTheTransactionRowFree() {
		Merchant m = bankPay();
		Transaction t = approved(m, "30.00");
		Refund first = refunds.create(request(m, t, "10.00")).refund();
		List<String> statusDuringCall = new ArrayList<>();
		List<UUID> secondDuringCall = new ArrayList<>();
		bankPay.reversal = r -> {
			statusDuringCall.add(jdbc.queryForObject("select status from refunds where id = ?", String.class, first.getId()));
			// If the worker held the transaction row lock, this request would wait for it (and time out): it must not.
			if (secondDuringCall.isEmpty()) {
				secondDuringCall.add(refunds.create(request(m, t, "5.00")).refund().getPublicId());
			}
			return com.kodicia.billing.transactions.adapter.ReversalResult.completed();
		};

		worker.runOnce();

		assertThat(bankPay.reversalTransactionActive).containsOnly(false);
		assertThat(statusDuringCall).as("PROCESSING was already committed before the call").containsOnly("PROCESSING");
		assertThat(secondDuringCall).hasSize(1);
		assertThat(refundStatusOf(first)).isEqualTo("COMPLETED");
		assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await(60, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
