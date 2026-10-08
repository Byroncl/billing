package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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

/**
 * Lock order and lock timeout of the gateway rate state row: a pay takes the TENANT lock first and then this row, and the
 * wait on the row is bounded like the tenant lock's (503, nothing written). Concurrent pays of one tenant, one of them
 * stuck on the row, all end within the bound: no deadlock.
 */
@TestPropertySource(properties = "kodicia.limits.lock-timeout-ms=500")
public class PayphoneQueueLockTimeoutTest extends QueueCommittedSupport {

	@Autowired
	PlatformTransactionManager transactionManager;

	/** Holds the row lock of the gateway's rate state in another transaction until released. */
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

	private void createRateStateRow(Long gatewayId) {
		jdbc.update("insert into gateway_rate_state (tenant_gateway_id, version) values (?, 0)", gatewayId);
	}

	@Test
	void aPayThatCannotGetTheRateStateRowInTimeAnswers503AndWritesNothing() throws Exception {
		Merchant m = committedPayphone();
		createRateStateRow(m.tenantGateway().getId());
		Seeded s = seedOpenSession(m, "10.00");
		Holder holder = holdRateStateRow(m.tenantGateway().getId());

		long started = System.nanoTime();
		Paid busy;
		try {
			busy = payOnce(m, s);
		}
		finally {
			holder.releaseAndWait();
		}
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

		assertThat(busy.status()).isEqualTo(503);
		assertThat(busy.contentType()).contains("problem+json");
		assertThat(elapsedMs).as("bounded wait").isLessThan(8000);
		assertThat(jdbc.queryForObject("select count(*) from transactions where tenant_id = ?", Long.class,
				m.tenant().getId())).isZero();
		assertThat(jdbc.queryForObject("select status from checkout_sessions where id = ?", String.class,
				s.session().getId())).isEqualTo("OPEN");
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs", Long.class)).isZero();
		assertThat(nextLinkSlotOf(m)).isNull();

		// Once the row is free the same session can be paid.
		assertThat(payOnce(m, s).status()).isEqualTo(200);
	}

	@Test
	void concurrentPaysOfOneTenantBlockedOnTheRowAllEndWithinTheBoundWithoutDeadlock() throws Exception {
		Merchant m = committedPayphone();
		createRateStateRow(m.tenantGateway().getId());
		List<Seeded> sessions = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			sessions.add(seedOpenSession(m, "10.00"));
		}
		Holder holder = holdRateStateRow(m.tenantGateway().getId());
		ExecutorService pool = Executors.newFixedThreadPool(sessions.size());
		CountDownLatch go = new CountDownLatch(1);
		List<Integer> statuses = new ArrayList<>();
		long started = System.nanoTime();
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (Seeded s : sessions) {
				futures.add(pool.submit(() -> {
					go.await();
					return payOnce(m, s).status();
				}));
			}
			go.countDown();
			for (Future<Integer> f : futures) {
				statuses.add(f.get(60, TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
			holder.releaseAndWait();
		}
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

		assertThat(statuses).as("none succeeded while the row was held").containsOnly(503);
		assertThat(elapsedMs).as("each waits at most the tenant lock bound and the row bound in turn")
				.isLessThan(30_000);
		assertThat(jdbc.queryForObject("select count(*) from transactions where tenant_id = ?", Long.class,
				m.tenant().getId())).isZero();

		// Afterwards all four can pay: nothing stayed locked.
		Instant t0 = clock.instant();
		for (Seeded s : sessions) {
			assertThat(payOnce(m, s).status()).isEqualTo(200);
		}
		assertThat(jdbc.queryForObject("select next_link_slot from gateway_rate_state where tenant_gateway_id = ?",
				Timestamp.class, m.tenantGateway().getId()).toInstant()).isEqualTo(t0.plusSeconds(40));
	}

	@Test
	void theTenantLockIsTakenBeforeTheRateStateRow() throws Exception {
		Merchant m = committedPayphone();
		setLimits(m, null, 100, null);
		createRateStateRow(m.tenantGateway().getId());
		Seeded s = seedOpenSession(m, "10.00");
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		// Another transaction holds the TENANT's lock row (not the rate state row).
		Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(st -> {
			jdbc.queryForList("select id from tenant_limits where tenant_id = ? for update", m.tenant().getId());
			locked.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
		Paid busy;
		try {
			busy = payOnce(m, s);
		}
		finally {
			release.countDown();
			holder.get(10, TimeUnit.SECONDS);
			pool.shutdown();
		}
		assertThat(busy.status()).as("blocked by the tenant lock before it ever reached the row").isEqualTo(503);
		assertThat(nextLinkSlotOf(m)).isNull();
	}
}
