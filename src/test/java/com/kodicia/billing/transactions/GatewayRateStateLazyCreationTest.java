package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.GatewayRateState;
import com.kodicia.billing.transactions.service.GatewayRateStateLock;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The state row of a gateway is created lazily and race-safely: several first uses at once (no tenant lock in front of
 * them, as the status-query budget will use it) all succeed, exactly one row exists, no transaction is left aborted by a
 * unique violation, and every thread gets its own slot. Real threads and real commits (H2 here, PostgreSQL in the
 * postgres group).
 */
public class GatewayRateStateLazyCreationTest extends QueueCommittedSupport {

	@Autowired
	GatewayRateStateLock lock;
	@Autowired
	PlatformTransactionManager transactionManager;

	@Test
	void manyFirstUsesAtOnceCreateOneRowAndEveryThreadGetsItsOwnSlot() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		assertThat(rateStateRows(m)).isZero();
		int threads = 8;
		Instant now = Instant.parse("2026-10-07T10:00:00Z");
		Duration spacing = GatewayRateState.spacing(6);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<Instant>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(() -> {
					ready.countDown();
					go.await();
					return new TransactionTemplate(transactionManager).execute(status -> {
						GatewayRateState state = lock.acquire(gatewayId);
						Instant slot = state.nextSlot(now);
						state.advance(slot, spacing);
						return slot;
					});
				}));
			}
			assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			List<Instant> slots = new ArrayList<>();
			for (Future<Instant> f : futures) {
				slots.add(f.get(60, TimeUnit.SECONDS));
			}
			List<Instant> expected = new ArrayList<>();
			for (int k = 0; k < threads; k++) {
				expected.add(now.plus(spacing.multipliedBy(k)));
			}
			assertThat(slots).as("every thread got a distinct slot").doesNotHaveDuplicates()
					.containsExactlyInAnyOrderElementsOf(expected);
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(rateStateRows(m)).as("exactly one row").isEqualTo(1);
		assertThat(jdbc.queryForObject("select next_link_slot from gateway_rate_state where tenant_gateway_id = ?",
				Timestamp.class, gatewayId).toInstant()).isEqualTo(now.plus(spacing.multipliedBy(threads)));
		assertThat(jdbc.queryForObject("select version from gateway_rate_state where tenant_gateway_id = ?",
				Long.class, gatewayId)).as("every use updated the row once").isEqualTo(threads);
	}

	@Test
	void anExistingRowIsLockedAndReturnedWithoutCreatingAnother() throws Exception {
		Merchant m = committedPayphone();
		Long gatewayId = m.tenantGateway().getId();
		new TransactionTemplate(transactionManager).executeWithoutResult(s -> lock.acquire(gatewayId));
		assertThat(rateStateRows(m)).isEqualTo(1);

		GatewayRateState again = new TransactionTemplate(transactionManager).execute(s -> lock.acquire(gatewayId));

		assertThat(again.getTenantGatewayId()).isEqualTo(gatewayId);
		assertThat(rateStateRows(m)).isEqualTo(1);
	}
}
