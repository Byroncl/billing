package com.kodicia.billing.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The outbox claim ({@code FOR UPDATE SKIP LOCKED}) with real parallelism. On H2 a second worker simply gets an empty
 * batch; on PostgreSQL concurrent workers must each get a DISJOINT, non-empty batch.
 */
class PgOutboxSkipLockedTest extends PgIntegrationTest {

	@Autowired
	OutboxService service;
	@Autowired
	OutboxJobRepository repository;

	private void enqueue(int n) {
		for (long i = 1; i <= n; i++) {
			service.enqueue("TEST", i, null);
		}
	}

	private static Set<Long> ids(List<OutboxJob> jobs) {
		return new HashSet<>(jobs.stream().map(OutboxJob::getId).toList());
	}

	@Test
	void aWorkerHoldingRowLocksMakesTheSecondWorkerTakeTheNextDisjointBatch() throws Exception {
		jdbc.update("delete from outbox_jobs");
		enqueue(40);
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		// Worker A: locks the 20 oldest due rows (skip locked) and keeps its transaction open.
		Future<Set<Long>> workerA = pool.submit(() -> tx.execute(s -> {
			Set<Long> mine = ids(repository.lockDue(Instant.now(), 20));
			locked.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return mine;
		}));
		assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
		// Worker B runs while A still holds its locks: it must neither block nor see A's rows.
		long started = System.nanoTime();
		Set<Long> b = ids(service.claimDue());
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
		release.countDown();
		Set<Long> a = workerA.get(10, TimeUnit.SECONDS);
		pool.shutdown();

		assertThat(a).hasSize(20);
		assertThat(b).as("second worker got a non-empty batch").hasSize(20);
		assertThat(Collections.disjoint(a, b)).as("disjoint batches").isTrue();
		assertThat(elapsedMs).as("did not wait for the other worker's locks").isLessThan(5000);
		assertThat(count("select count(*) from outbox_jobs where status = 'PROCESSING'")).isEqualTo(20);
		assertThat(count("select count(*) from outbox_jobs where status = 'PENDING'")).isEqualTo(20);
		// Nothing was lost: A's rows are claimable once A let go.
		assertThat(ids(service.claimDue())).isEqualTo(a);
	}

	@Test
	void twoWorkersStartedAtTheSameInstantAlwaysClaimDisjointFullBatches() throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			for (int round = 0; round < 25; round++) {
				jdbc.update("delete from outbox_jobs");
				enqueue(60);
				CyclicBarrier barrier = new CyclicBarrier(2);
				Future<Set<Long>> a = pool.submit(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					return ids(service.claimDue());
				});
				Future<Set<Long>> b = pool.submit(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					return ids(service.claimDue());
				});
				Set<Long> first = a.get(30, TimeUnit.SECONDS);
				Set<Long> second = b.get(30, TimeUnit.SECONDS);
				assertThat(first).as("round %d worker A", round).hasSize(20);
				assertThat(second).as("round %d worker B", round).hasSize(20);
				assertThat(Collections.disjoint(first, second)).as("round %d disjoint", round).isTrue();
				assertThat(count("select count(*) from outbox_jobs where status = 'PROCESSING'")).isEqualTo(40);
			}
		}
		finally {
			pool.shutdown();
		}
	}
}
