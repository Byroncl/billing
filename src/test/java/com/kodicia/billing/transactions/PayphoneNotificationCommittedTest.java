package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The notification endpoint with REAL commits and real threads (no test-managed transaction): concurrent notifications for
 * one transaction make its VERIFY job due and record exactly one event, without errors and without a duplicate job; the
 * approval still comes only from the worker's confirming query.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PayphoneNotificationCommittedTest extends PayphoneTestSupport {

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
			gatewayIds.stream().filter(id -> jdbc.queryForObject("select code from gateways where id = ?", String.class, id)
					.startsWith("GW")).forEach(id -> jdbc.update("delete from gateways where id = ?", id));
		}
	}

	private Merchant payphone(String key) {
		Merchant m = payphoneMerchant();
		merchants.add(m);
		TenantGateway tg = m.tenantGateway();
		tg.rotateNotificationKey(key);
		tenantGateways.saveAndFlush(tg);
		return m;
	}

	private String notifyOnce(String key, String ref) throws Exception {
		var response = mvc.perform(post("/api/v1/webhooks/payphone/" + key + "/NotificacionPago")
				.contentType(MediaType.APPLICATION_JSON)
				.content(("{\"ClientTransactionId\":\"" + ref + "\",\"StatusCode\":3}").getBytes(StandardCharsets.UTF_8)))
				.andReturn().getResponse();
		return response.getStatus() + " " + response.getContentAsString().replace(" ", "");
	}

	@Test
	void concurrentNotificationsForOneTransactionScheduleOneCheckAndRecordOneEvent() throws Exception {
		String key = PayphoneNotificationTest.newKey();
		Merchant m = payphone(key);
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andReturn();
		Long id = jdbc.queryForObject("select id from transactions where tenant_id = ?", Long.class, m.tenant().getId());
		String ref = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, id))
				.isEqualTo("AWAITING_PAYMENT");
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":424242}");
		PAYPHONE.requests.clear();

		int threads = 16;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch go = new CountDownLatch(1);
		List<String> answers = new ArrayList<>();
		try {
			List<Future<String>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				Callable<String> call = () -> {
					go.await();
					return notifyOnce(key, ref);
				};
				futures.add(pool.submit(call));
			}
			go.countDown();
			for (Future<String> f : futures) {
				answers.add(f.get(60, TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(answers).as("no error, no 5xx, every caller got the success answer")
				.allMatch(a -> a.equals("200 {\"Response\":true,\"ErrorCode\":\"000\"}"));
		assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ? "
				+ "and event_type = 'PROVIDER_NOTIFIED'", Long.class, id)).as("one event for the burst").isEqualTo(1L);
		assertThat(jobCount("VERIFY", id)).as("one job per transaction").isEqualTo(1L);
		Timestamp next = jdbc.queryForObject("select next_attempt_at from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.class, id);
		assertThat(next.toInstant()).as("due now").isBeforeOrEqualTo(Instant.now());
		assertThat(PAYPHONE.requests).as("the requests queried nothing").isEmpty();
		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, id))
				.isEqualTo("AWAITING_PAYMENT");

		worker.runOnce();

		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, id))
				.isEqualTo("APPROVED");
		assertThat(jdbc.queryForList("select event_type || '|' || source from transaction_events where transaction_id = ? order by id",
				String.class, id)).containsExactly("CREATED|WIDGET", "LINK_CREATED|WIDGET", "PROVIDER_NOTIFIED|NOTIFICATION",
						"APPROVED|NOTIFICATION");
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1L);
	}

	@Test
	void notificationsRacingTheWorkerNeverBreakAnything() throws Exception {
		String key = PayphoneNotificationTest.newKey();
		Merchant m = payphone(key);
		Seeded s = seedOpenSession(m, "10.05");
		pay(s.token()).andReturn();
		Long id = jdbc.queryForObject("select id from transactions where tenant_id = ?", Long.class, m.tenant().getId());
		String ref = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":1}");
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), id);

		ExecutorService pool = Executors.newFixedThreadPool(9);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<String>> futures = new ArrayList<>();
		try {
			for (int i = 0; i < 8; i++) {
				futures.add(pool.submit(() -> {
					go.await();
					return notifyOnce(key, ref);
				}));
			}
			Future<Integer> work = pool.submit(() -> {
				go.await();
				return worker.runOnce();
			});
			go.countDown();
			for (Future<String> f : futures) {
				assertThat(f.get(60, TimeUnit.SECONDS)).startsWith("200 ");
			}
			work.get(60, TimeUnit.SECONDS);
		}
		finally {
			pool.shutdownNow();
		}

		// The racing worker claims jobs with SKIP LOCKED, so when a notification holds the VERIFY row at that instant it
		// legitimately skips it and processes nothing. The outcome after the race must still be consistent: one more
		// pass (what the scheduler does on its next tick) settles it, and a job that is already done is not touched again.
		worker.runOnce();

		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, id))
				.isEqualTo("APPROVED");
		assertThat(jobCount("VERIFY", id)).isEqualTo(1L);
		assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ? and event_type = 'APPROVED'",
				Long.class, id)).isEqualTo(1L);
		assertThat(jobCount("WEBHOOK", id)).isEqualTo(1L);
	}
}
