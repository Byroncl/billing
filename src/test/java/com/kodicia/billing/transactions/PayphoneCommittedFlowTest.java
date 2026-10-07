package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Payphone flow with REAL commits (no test-managed transaction): proves the link is created after the pay commits and
 * outside any transaction, and that concurrent result polls cannot stampede Payphone.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PayphoneCommittedFlowTest extends PayphoneTestSupport {

	private final List<Merchant> merchants = new ArrayList<>();

	@BeforeEach
	void clean() {
		merchants.clear();
	}

	@AfterEach
	void cleanUp() {
		for (Merchant m : merchants) {
			Long tenantId = m.tenant().getId();
			List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
					Long.class, tenantId);
			jdbc.update("delete from outbox_jobs");
			jdbc.update("delete from transactions where tenant_id = ?", tenantId);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
			jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from tenants where id = ?", tenantId);
			gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
		}
	}

	private Merchant payphone() {
		Merchant m = payphoneMerchant();
		merchants.add(m);
		return m;
	}

	private Merchant fakeLink() {
		Merchant m = fakeLinkMerchant();
		merchants.add(m);
		return m;
	}

	@Test
	void theLinkIsCreatedAfterCommitAndOutsideAnyTransaction() throws Exception {
		Merchant m = fakeLink();
		Seeded s = seedOpenSession(m, "10.05");
		AtomicReference<Long> pendingRowsVisibleDuringInitiation = new AtomicReference<>();
		linkAdapter.duringInitiation = () -> pendingRowsVisibleDuringInitiation.set(jdbc.queryForObject(
				"select count(*) from transactions where tenant_id = ? and status = 'PENDING' "
						+ "and gateway_client_ref is not null",
				Long.class, m.tenant().getId()));

		pay(s.token()).andExpect(status().isOk());

		assertThat(linkAdapter.initiations).hasSize(1);
		assertThat(linkAdapter.initiationTransactionActive).containsExactly(false);
		assertThat(pendingRowsVisibleDuringInitiation.get()).as("the pay transaction was already committed").isEqualTo(1L);
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'VERIFY'", Long.class))
				.isEqualTo(1L);
		assertThat(linkAdapter.initiations.get(0).clientRef()).hasSize(14);
		assertThat(linkAdapter.initiations.get(0).toString()).doesNotContain("token");
	}

	@Test
	void aFailedInitiationCommitsFailedStatusWebhookAndCancelledVerifyJob() throws Exception {
		Merchant m = fakeLink();
		linkAdapter.initiation = r -> {
			throw new IllegalStateException("provider down");
		};
		Seeded s = seedOpenSession(m, "10.05");

		pay(s.token()).andExpect(status().isBadGateway());

		Long id = jdbc.queryForObject("select id from transactions where tenant_id = ?", Long.class,
				m.tenant().getId());
		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, id))
				.isEqualTo("FAILED");
		assertThat(jobStatus("VERIFY", id)).isEqualTo("SKIPPED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
	}

	@Test
	void aFakeLinkInitiationResultIsStoredAndAnsweredAsIs() throws Exception {
		Merchant m = fakeLink();
		Instant expires = Instant.now().plus(Duration.ofMinutes(30)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		linkAdapter.initiation = r -> new InitiationResult("https://payp.page.link/zzz", expires, null);
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		assertThat(jdbc.queryForObject("select payment_url from transactions where tenant_id = ?", String.class,
				m.tenant().getId())).isEqualTo("https://payp.page.link/zzz");
	}

	@Test
	void concurrentResultPollsHitPayphoneAtMostOncePerInterval() throws Exception {
		Merchant m = payphone();
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andExpect(status().isOk());
		PAYPHONE.requests.clear();
		PAYPHONE.sale = r -> {
			try {
				Thread.sleep(150);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return Reply.status(404);
		};

		int threads = 12;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<Integer>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				Callable<Integer> poll = () -> {
					go.await();
					return result(s.token()).andReturn().getResponse().getStatus();
				};
				futures.add(pool.submit(poll));
			}
			go.countDown();
			for (Future<Integer> f : futures) {
				assertThat(f.get(30, TimeUnit.SECONDS)).isEqualTo(200);
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(PAYPHONE.saleRequests()).as("one Payphone query for %d concurrent polls", threads).hasSize(1);
	}

	@Test
	void aPayWithoutItsLinkIsFinalizedByTheVerifierAfterTheTtl() throws Exception {
		Merchant m = payphone();
		Seeded s = seedOpenSession(m, "10.05");
		// Simulates the crash after commit: the DB part of the pay only.
		Long id = new org.springframework.transaction.support.TransactionTemplate(transactionManager())
				.execute(st -> payments().open(s.session().getId()).transaction().getId());
		PAYPHONE.sale = r -> Reply.status(404);
		jdbc.update("update transactions set created_at = ? where id = ?",
				java.sql.Timestamp.from(Instant.now().minus(Duration.ofHours(1)).minusSeconds(130)), id);

		makeJobDueNow(id);
		worker.runOnce();

		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, id))
				.isEqualTo("EXPIRED");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1);
	}

	private void makeJobDueNow(Long id) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = 'VERIFY' and aggregate_id = ?",
				java.sql.Timestamp.from(Instant.now().minusSeconds(1)), id);
	}

	@org.springframework.beans.factory.annotation.Autowired
	org.springframework.transaction.PlatformTransactionManager transactionManager;
	@org.springframework.beans.factory.annotation.Autowired
	com.kodicia.billing.transactions.service.PaymentService payments;

	private org.springframework.transaction.PlatformTransactionManager transactionManager() {
		return transactionManager;
	}

	private com.kodicia.billing.transactions.service.PaymentService payments() {
		return payments;
	}
}
