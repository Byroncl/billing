package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real threads and real commits: the unique constraint of (tenant_id, idem_key) arbitrates racing requests. Every
 * row it creates is removed afterwards because these tests are not rolled back.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class IdempotencyKeyConcurrencyTest extends TransactionsTestSupport {

	static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	PlatformTransactionManager transactionManager;

	private Merchant merchant;

	@BeforeEach
	void setUp() {
		merchant = merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
	}

	@AfterEach
	void cleanUp() {
		Long tenantId = merchant.tenant().getId();
		List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
				Long.class, tenantId);
		jdbc.update("delete from idempotency_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from transactions where tenant_id = ?", tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	private MvcResult send(String key, String amount) throws Exception {
		return send(merchant, key, amount);
	}

	private MvcResult send(Merchant as, String key, String amount) throws Exception {
		return mvc.perform(post(SESSIONS).header(KEY_HEADER, as.apiKey()).header("Idempotency-Key", key)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"externalId\":\"race\",\"amount\":" + amount + ",\"gatewayCode\":\"" + merchant.code()
						+ "\"}"))
				.andReturn();
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	@Test
	void concurrentRequestsWithOneKeyCreateExactlyOneSession() throws Exception {
		int threads = 8;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<MvcResult>> futures = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			Callable<MvcResult> task = () -> {
				ready.countDown();
				go.await();
				return send("race-key", "10.00");
			};
			futures.add(pool.submit(task));
		}
		ready.await();
		go.countDown();
		List<MvcResult> results = new ArrayList<>();
		for (Future<MvcResult> f : futures) {
			results.add(f.get(30, TimeUnit.SECONDS));
		}
		pool.shutdown();

		List<MvcResult> created = results.stream()
				.filter(r -> r.getResponse().getStatus() == 201 && r.getResponse().getHeader("Idempotent-Replayed") == null)
				.toList();
		assertThat(created).as("exactly one request actually created the session").hasSize(1);
		// Every other response is a retry-safe 409 or a replay of the winner (same token): never a second session.
		String token = JSON.readTree(created.get(0).getResponse().getContentAsString()).get("token").asString();
		for (MvcResult r : results) {
			int status = r.getResponse().getStatus();
			assertThat(status).isIn(201, 409);
			if (status == 201) {
				assertThat(JSON.readTree(r.getResponse().getContentAsString()).get("token").asString())
						.isEqualTo(token);
			}
			else {
				assertThat(r.getResponse().getContentType()).contains("problem+json");
			}
		}
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", merchant.tenant().getId()))
				.isEqualTo(1);
		assertThat(count("select count(*) from idempotency_keys where tenant_id = ?", merchant.tenant().getId()))
				.isEqualTo(1);

		// After the race a retry is simply a replay of the one session.
		MvcResult retry = send("race-key", "10.00");
		assertThat(retry.getResponse().getStatus()).isEqualTo(201);
		assertThat(retry.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
		assertThat(JSON.readTree(retry.getResponse().getContentAsString()).get("token").asString()).isEqualTo(token);
	}

	@Test
	void oneStringRacedByTwoApiKeysCreatesExactlyOneSessionPerKey() throws Exception {
		Merchant keyA = merchant;
		Merchant keyB = siblingKey(merchant, ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
		int threads = 8;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<MvcResult>> futures = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			Merchant as = i % 2 == 0 ? keyA : keyB;
			futures.add(pool.submit(() -> {
				ready.countDown();
				go.await();
				return send(as, "cross-key", "10.00");
			}));
		}
		ready.await();
		go.countDown();
		List<MvcResult> results = new ArrayList<>();
		for (Future<MvcResult> f : futures) {
			results.add(f.get(30, TimeUnit.SECONDS));
		}
		pool.shutdown();

		Long tenantId = merchant.tenant().getId();
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", tenantId)).isEqualTo(2);
		assertThat(count("select count(*) from idempotency_keys where tenant_id = ?", tenantId)).isEqualTo(2);
		assertThat(count("select count(distinct api_key_id) from idempotency_keys where tenant_id = ?", tenantId))
				.isEqualTo(2);
		// Per key: exactly one creator, and every other response is a 409 or a replay of THAT key's session.
		String[] tokens = new String[2];
		for (int k = 0; k < 2; k++) {
			List<MvcResult> mine = new ArrayList<>();
			for (int i = k; i < threads; i += 2) {
				mine.add(results.get(i));
			}
			List<MvcResult> created = mine.stream().filter(
					r -> r.getResponse().getStatus() == 201 && r.getResponse().getHeader("Idempotent-Replayed") == null)
					.toList();
			assertThat(created).as("key %d creates exactly once", k).hasSize(1);
			tokens[k] = JSON.readTree(created.get(0).getResponse().getContentAsString()).get("token").asString();
			for (MvcResult r : mine) {
				assertThat(r.getResponse().getStatus()).isIn(201, 409);
				if (r.getResponse().getStatus() == 201) {
					assertThat(JSON.readTree(r.getResponse().getContentAsString()).get("token").asString())
							.isEqualTo(tokens[k]);
				}
			}
		}
		assertThat(tokens[0]).isNotEqualTo(tokens[1]);
		// After the race each key replays its own session.
		for (int k = 0; k < 2; k++) {
			MvcResult retry = send(k == 0 ? keyA : keyB, "cross-key", "10.00");
			assertThat(retry.getResponse().getStatus()).isEqualTo(201);
			assertThat(retry.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
			assertThat(JSON.readTree(retry.getResponse().getContentAsString()).get("token").asString())
					.isEqualTo(tokens[k]);
		}
	}

	@Test
	void aRequestRacingAnUncommittedKeyIs409AndLeavesNoSessionBehind() throws Exception {
		Seeded other = seedOpenSession(merchant, "5.00");
		Long tenantId = merchant.tenant().getId();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		CountDownLatch inserted = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);

		// "First request still being processed": its key row exists but is not committed yet.
		Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
			jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
					+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
					tenantId, merchant.key().getId(), "busy-key", "0".repeat(64), other.session().getId(), "x", Timestamp.from(Instant.now()),
					Timestamp.from(Instant.now().plusSeconds(3600)));
			inserted.countDown();
			try {
				commit.await(20, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		inserted.await();
		Future<MvcResult> loser = pool.submit(() -> send("busy-key", "10.00"));
		Thread.sleep(500);
		commit.countDown();
		holder.get(20, TimeUnit.SECONDS);
		MvcResult result = loser.get(30, TimeUnit.SECONDS);
		pool.shutdown();

		assertThat(result.getResponse().getStatus()).isEqualTo(409);
		assertThat(result.getResponse().getContentType()).contains("problem+json");
		assertThat(result.getResponse().getContentAsString()).doesNotContain("chk_");
		// The loser's own session was rolled back with it: only the seeded one remains.
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", tenantId)).isEqualTo(1);
		assertThat(count("select count(*) from idempotency_keys where tenant_id = ?", tenantId)).isEqualTo(1);
	}

	@Test
	void concurrentRequestsWithDifferentKeysAllSucceed() throws Exception {
		int threads = 5;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		List<Future<MvcResult>> futures = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			String key = "k-" + i;
			futures.add(pool.submit(() -> send(key, "10.00")));
		}
		for (Future<MvcResult> f : futures) {
			assertThat(f.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
		}
		pool.shutdown();
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", merchant.tenant().getId()))
				.isEqualTo(threads);
	}
}
