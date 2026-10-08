package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * The link queue with REAL commits and REAL parallelism (a 600 s maximum wait so a large burst is not refused): slot
 * allocation never hands the same slot twice and keeps the spacing exactly, whatever the number of threads and gateways,
 * and a refused pay (backpressure) leaves nothing behind. Runs on H2 here and on PostgreSQL in the postgres group.
 */
@TestPropertySource(properties = "kodicia.gateways.payphone.max-queue-wait=600s")
public class PayphoneQueueCommittedFlowTest extends QueueCommittedSupport {

	private List<Paid> payInParallel(List<Merchant> targets, int perMerchant) throws Exception {
		List<java.util.concurrent.Callable<Paid>> calls = new ArrayList<>();
		for (Merchant m : targets) {
			for (int i = 0; i < perMerchant; i++) {
				Seeded s = seedOpenSession(m, "10.00");
				calls.add(() -> payOnce(m, s));
			}
		}
		ExecutorService pool = Executors.newFixedThreadPool(calls.size());
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<Paid>> futures = new ArrayList<>();
			for (java.util.concurrent.Callable<Paid> call : calls) {
				futures.add(pool.submit(() -> {
					go.await();
					return call.call();
				}));
			}
			go.countDown();
			List<Paid> out = new ArrayList<>();
			for (Future<Paid> f : futures) {
				out.add(f.get(120, TimeUnit.SECONDS));
			}
			return out;
		}
		finally {
			pool.shutdownNow();
		}
	}

	private List<Instant> queuedSlots(Merchant m) {
		return jdbc.queryForList("select link_slot_at from transactions where tenant_gateway_id = ? "
				+ "and status = 'QUEUED' order by link_slot_at", Timestamp.class, m.tenantGateway().getId()).stream()
				.map(Timestamp::toInstant).toList();
	}

	private void assertExactSlots(Merchant m, Instant t0, int pays) {
		List<Instant> slots = queuedSlots(m);
		List<Instant> expected = new ArrayList<>();
		for (int k = 1; k < pays; k++) {
			expected.add(t0.plusSeconds(SPACING_SECONDS * k));
		}
		assertThat(slots).as("no duplicate slot, spacing exact").containsExactlyElementsOf(expected);
		assertThat(nextLinkSlotOf(m)).isEqualTo(t0.plusSeconds(SPACING_SECONDS * pays));
		assertThat(rateStateRows(m)).isEqualTo(1);
	}

	@Test
	void twoConcurrentPaysOfOneGatewayGetDistinctSlots() throws Exception {
		Merchant m = committedPayphone();
		Instant t0 = clock.instant();

		List<Paid> paid = payInParallel(List.of(m), 2);

		assertThat(paid).extracting(Paid::status).containsOnly(200);
		assertThat(paid.stream().filter(p -> p.body().has("queue")).count()).as("one immediate, one queued")
				.isEqualTo(1);
		assertExactSlots(m, t0, 2);
		assertThat(PAYPHONE.linkRequests()).hasSize(1);
	}

	@Test
	void sixteenThreadsOnTwoGatewaysNeverDuplicateASlotAndKeepTheSpacing() throws Exception {
		Merchant a = committedPayphone();
		Merchant b = committedPayphone();
		Instant t0 = clock.instant();

		List<Paid> paid = payInParallel(List.of(a, b), 8);

		assertThat(paid).as("every pay answered 200: no deadlock, no lock timeout").extracting(Paid::status)
				.containsOnly(200);
		assertExactSlots(a, t0, 8);
		assertExactSlots(b, t0, 8);
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = ?", Long.class,
				"INITIATE_LINK")).isEqualTo(14);
		assertThat(PAYPHONE.linkRequests()).as("only the two immediate links").hasSize(2);
		// Positions are 1..7 per gateway once everything is queued.
		for (Paid p : paid) {
			if (p.body().has("queue")) {
				assertThat(p.body().get("queue").get("position").asInt()).isBetween(1, 7);
			}
		}
	}

	@Test
	void aRefusedPayLeavesNothingCommittedAndALaterRetrySucceeds() throws Exception {
		Merchant m = committedPayphone();
		Instant t0 = clock.instant();
		// 600 s maximum wait here: fill it with 61 slots (t0 .. t0+600) by moving the next free slot directly.
		payOnce(m);
		jdbc.update("update gateway_rate_state set next_link_slot = ? where tenant_gateway_id = ?",
				Timestamp.from(t0.plusSeconds(601)), m.tenantGateway().getId());
		Seeded s = seedOpenSession(m, "10.00");
		long transactionsBefore = jdbc.queryForObject("select count(*) from transactions", Long.class);
		long eventsBefore = jdbc.queryForObject("select count(*) from transaction_events", Long.class);
		long jobsBefore = jdbc.queryForObject("select count(*) from outbox_jobs", Long.class);

		Paid refused = payOnce(m, s);

		assertThat(refused.status()).isEqualTo(503);
		assertThat(refused.retryAfter()).as("capped at the documented maximum").isEqualTo("60");
		assertThat(refused.contentType()).contains("application/problem+json");
		assertThat(jdbc.queryForObject("select count(*) from transactions", Long.class)).isEqualTo(transactionsBefore);
		assertThat(jdbc.queryForObject("select count(*) from transaction_events", Long.class)).isEqualTo(eventsBefore);
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs", Long.class)).isEqualTo(jobsBefore);
		assertThat(nextLinkSlotOf(m)).as("the slot was not consumed (rolled back)").isEqualTo(t0.plusSeconds(601));
		assertThat(jdbc.queryForObject("select status from checkout_sessions where id = ?", String.class,
				s.session().getId())).isEqualTo("OPEN");
		assertThat(jdbc.queryForObject("select completed_at from checkout_sessions where id = ?", Timestamp.class,
				s.session().getId())).isNull();

		clock.advance(Duration.ofSeconds(2));
		Paid retried = payOnce(m, s);
		assertThat(retried.status()).isEqualTo(200);
		assertThat(retried.body().get("phase").asString()).isEqualTo("QUEUED");
		assertThat(nextLinkSlotOf(m)).isEqualTo(t0.plusSeconds(611));
	}
}
