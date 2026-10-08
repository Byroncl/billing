package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.domain.StatusBucket;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.StatusBudget;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * The status-query budget with REAL commits and REAL parallelism (H2 here, PostgreSQL in the postgres group): any number of
 * threads taking tokens at once never take more than the bucket holds, reservations are distinct, the lazy creation of the row
 * is race-safe, the pay (tenant lock, then the row) and the budget (the row only) never deadlock, and the row is not locked
 * while the provider is called.
 */
@TestPropertySource(properties = "kodicia.gateways.payphone.max-queue-wait=600s")
public class StatusBudgetCommittedTest extends QueueCommittedSupport {

	static final GatewayRateLimits LIMITS = new GatewayRateLimits(0, 25, null);

	@Autowired
	StatusBudget budget;

	private <T> List<T> inParallel(int threads, Callable<T> task) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<T>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(() -> {
					ready.countDown();
					go.await();
					return task.call();
				}));
			}
			assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			List<T> out = new ArrayList<>();
			for (Future<T> f : futures) {
				out.add(f.get(120, TimeUnit.SECONDS));
			}
			return out;
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	void sixteenThreadsTakingTokensAtOnceNeverTakeMoreThanTheBucketHoldsAndTheRowIsCreatedOnce() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		Instant now = Instant.parse("2026-10-07T10:00:00Z");
		assertThat(rateStateRows(m)).isZero();

		List<StatusBudget.Decision> decisions = inParallel(16, () -> budget.tryTake(gatewayId, LIMITS, now));

		assertThat(decisions.stream().filter(StatusBudget.Decision::granted).count()).as("exactly the burst").isEqualTo(5);
		assertThat(decisions.stream().filter(d -> !d.granted() && !d.reserved()).count()).as("the others are denied, not reserved")
				.isEqualTo(11);
		assertThat(rateStateRows(m)).as("exactly one row").isEqualTo(1);
		assertThat(bucketTokens(m)).as("empty, never negative: a non-reserving take owes nothing").isEqualByComparingTo("0");
		assertThat(bucketRefilledAt(m)).isEqualTo(now);
	}

	@Test
	void sixteenThreadsReservingAtOnceGetDistinctOrderedDelays() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		Instant now = Instant.parse("2026-10-07T10:00:00Z");

		List<StatusBudget.Decision> decisions = inParallel(16,
				() -> budget.reserve(gatewayId, LIMITS, now, StatusBudget.MAX_WAIT));

		assertThat(decisions.stream().filter(StatusBudget.Decision::granted).count()).isEqualTo(5);
		List<Duration> waits = decisions.stream().filter(d -> !d.granted()).peek(d -> assertThat(d.reserved()).isTrue())
				.map(StatusBudget.Decision::delay).sorted().toList();
		List<Duration> expected = new ArrayList<>();
		for (int k = 1; k <= 11; k++) {
			expected.add(Duration.ofMillis(2400L * k));
		}
		assertThat(waits).as("one refill interval apart, none twice").containsExactlyElementsOf(expected);
		assertThat(bucketTokens(m)).as("5 granted + 11 promised").isEqualByComparingTo("-11");
		assertThat(rateStateRows(m)).isEqualTo(1);
	}

	@Test
	void takingTokensWithTheRealClockNeverExceedsTheBurstPlusTheRefillOfTheElapsedTime() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		long started = System.nanoTime();

		List<Integer> grantedPerThread = inParallel(16, () -> {
			int granted = 0;
			for (int i = 0; i < 25; i++) {
				if (budget.tryTake(gatewayId, LIMITS, Instant.now()).granted()) {
					granted++;
				}
			}
			return granted;
		});

		double elapsedSeconds = (System.nanoTime() - started) / 1e9;
		int granted = grantedPerThread.stream().mapToInt(Integer::intValue).sum();
		assertThat(granted).as("burst + refill of %.2f s", elapsedSeconds)
				.isLessThanOrEqualTo(StatusBucket.BURST + (int) Math.floor(elapsedSeconds * 25 / 60));
		assertThat(granted).isGreaterThanOrEqualTo(StatusBucket.BURST);
		assertThat(rateStateRows(m)).isEqualTo(1);
	}

	@Test
	void paysAndStatusBudgetTakersOfOneGatewayNeverDeadlockAndEveryoneFinishes() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		Instant t0 = clock.instant();
		List<Seeded> sessions = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			sessions.add(seedOpenSession(m, "10.00"));
		}
		List<Callable<Object>> calls = new ArrayList<>();
		for (Seeded s : sessions) {
			// The pay takes the tenant lock and then the row.
			calls.add(() -> payOnce(m, s).status());
		}
		for (int i = 0; i < 8; i++) {
			// The budget takes the row only.
			calls.add(() -> {
				int granted = 0;
				for (int k = 0; k < 15; k++) {
					if (budget.reserve(gatewayId, LIMITS, t0, StatusBudget.MAX_WAIT).granted()) {
						granted++;
					}
				}
				return granted;
			});
		}
		ExecutorService pool = Executors.newFixedThreadPool(calls.size());
		CountDownLatch go = new CountDownLatch(1);
		List<Object> results = new ArrayList<>();
		try {
			List<Future<Object>> futures = new ArrayList<>();
			for (Callable<Object> call : calls) {
				futures.add(pool.submit(() -> {
					go.await();
					return call.call();
				}));
			}
			go.countDown();
			for (Future<Object> f : futures) {
				results.add(f.get(120, TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(results.subList(0, 8)).as("every pay answered 200: no deadlock, no lock timeout").containsOnly(200);
		assertThat(results.subList(8, 16).stream().mapToInt(o -> (Integer) o).sum()).as("the burst, once").isEqualTo(5);
		assertThat(rateStateRows(m)).isEqualTo(1);
		assertThat(nextLinkSlotOf(m)).as("the 8 pays took 8 distinct consecutive slots").isEqualTo(t0.plusSeconds(80));
		assertThat(bucketTokens(m)).as("5 granted, 115 promised (276 s of refill, inside the 5 minute cap)").isEqualByComparingTo("-115");
	}

	@Test
	void theRowIsNotLockedWhileTheProviderIsCalled() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		Instant t0 = clock.instant();
		Paid p = payOnce(m);
		assertThat(p.status()).isEqualTo(200);
		List<Boolean> grantedDuringTheCall = new CopyOnWriteArrayList<>();
		List<Long> elapsedMillis = new CopyOnWriteArrayList<>();
		PAYPHONE.sale = r -> {
			long start = System.nanoTime();
			// Another transaction takes a token of the same gateway while the VERIFY job's provider call is in progress.
			grantedDuringTheCall.add(budget.tryTake(gatewayId, LIMITS, clock.instant()).granted());
			elapsedMillis.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
			return Reply.status(404);
		};

		drainWorkerAt(t0.plusSeconds(5));

		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(grantedDuringTheCall).as("the row was free: the token was taken at once").containsExactly(true);
		assertThat(elapsedMillis.get(0)).as("no wait on a lock held by the caller").isLessThan(3000);
		assertThat(bucketTokens(m)).as("one token for the job, one for the other transaction").isEqualByComparingTo("3");
	}
}
