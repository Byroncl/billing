package com.kodicia.billing.postgres;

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
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T19 on real PostgreSQL: many threads, one Idempotency-Key. PostgreSQL aborts a transaction after a failed statement
 * (a unique violation), so the loser path must not run anything after it and must not poison the connection pool.
 */
class PgIdempotencyRaceTest extends PgIntegrationTest {

	private MvcResult send(Merchant m, String key) throws Exception {
		return mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey()).header("Idempotency-Key", key)
				.contentType(MediaType.APPLICATION_JSON).content("{\"externalId\":\"race\",\"amount\":10.00,"
						+ "\"gatewayCode\":\"" + m.code() + "\"}"))
				.andReturn();
	}

	private List<MvcResult> race(List<Callable<MvcResult>> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		CountDownLatch ready = new CountDownLatch(tasks.size());
		CountDownLatch go = new CountDownLatch(1);
		List<Future<MvcResult>> futures = new ArrayList<>();
		for (Callable<MvcResult> t : tasks) {
			futures.add(pool.submit(() -> {
				ready.countDown();
				go.await();
				return t.call();
			}));
		}
		ready.await();
		go.countDown();
		List<MvcResult> out = new ArrayList<>();
		for (Future<MvcResult> f : futures) {
			out.add(f.get(60, TimeUnit.SECONDS));
		}
		pool.shutdown();
		return out;
	}

	private void assertPoolHealthy() throws Exception {
		// Every pooled connection must be usable (none left in "current transaction is aborted").
		ExecutorService pool = Executors.newFixedThreadPool(12);
		List<Future<Integer>> probes = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			probes.add(pool.submit(() -> jdbc.queryForObject("select 1", Integer.class)));
		}
		for (Future<Integer> p : probes) {
			assertThat(p.get(20, TimeUnit.SECONDS)).isEqualTo(1);
		}
		pool.shutdown();
	}

	private void raceOneKey(Merchant m, String label) throws Exception {
		for (int round = 0; round < 5; round++) {
			String key = label + "-" + round;
			List<Callable<MvcResult>> tasks = new ArrayList<>();
			for (int i = 0; i < 16; i++) {
				tasks.add(() -> send(m, key));
			}
			List<MvcResult> results = race(tasks);
			List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
			assertThat(statuses).as("%s round %d: no 500 and no other surprise", label, round)
					.allSatisfy(s -> assertThat(s).isIn(201, 409));
			assertThat(statuses).contains(201);
			assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 201
					&& r.getResponse().getHeader("Idempotent-Replayed") == null)).as("exactly one creator").hasSize(1);
			assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", m.id()))
					.as("%s round %d: one session per key so far", label, round).isEqualTo(round + 1);
			assertThat(count("select count(*) from idempotency_keys where tenant_id = ? and idem_key = ?", m.id(), key))
					.isEqualTo(1);
		}
		assertPoolHealthy();
	}

	@Test
	void oneKeyManyThreadsCreatesOneSessionForATenantWithoutLimits() throws Exception {
		raceOneKey(merchant(ApiKeyScope.TRANSACTIONS_CREATE), "nolimits");
	}

	@Test
	void oneKeyManyThreadsCreatesOneSessionForATenantWithALimitsRow() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		setLimits(m, null, 1000, null);
		raceOneKey(m, "limits");
	}

	@Test
	void theUniqueViolationLoserAnswers409OrReplaysNever500AndLeavesNoBrokenConnection() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		setLimits(m, null, 1000, null);
		Long seededSession = jdbc.queryForObject(
				"insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, external_id, amount, token_hash, "
						+ "status, expires_at, created_at, updated_at) values (gen_random_uuid(), ?, ?, 'seed', 5.00, "
						+ "'seed-hash-" + System.nanoTime() + "', 'OPEN', now() + interval '1 hour', now(), now()) returning id",
				Long.class, m.id(), m.tenantGateway().getId());
		CountDownLatch inserted = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);
		ExecutorService holderPool = Executors.newSingleThreadExecutor();
		// The first request "still in flight": its key row exists, uncommitted (the unique index entry is pending).
		Future<?> holder = holderPool.submit(() -> new TransactionTemplate(transactionManager)
				.executeWithoutResult(s -> {
					jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
							+ "checkout_session_id, token_encrypted, created_at, expires_at) "
							+ "values (?, ?, 'busy', ?, ?, 'x', ?, ?)", m.id(), m.key().getId(),
							"0".repeat(64), seededSession, Timestamp.from(Instant.now()),
							Timestamp.from(Instant.now().plusSeconds(3600)));
					inserted.countDown();
					try {
						commit.await(30, TimeUnit.SECONDS);
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}));
		inserted.await();
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			tasks.add(() -> send(m, "busy"));
		}
		ExecutorService racers = Executors.newSingleThreadExecutor();
		Future<List<MvcResult>> racing = racers.submit(() -> race(tasks));
		Thread.sleep(700);
		commit.countDown();
		holder.get(20, TimeUnit.SECONDS);
		List<Integer> statuses = racing.get(60, TimeUnit.SECONDS).stream().map(r -> r.getResponse().getStatus())
				.toList();
		racers.shutdown();
		holderPool.shutdown();

		// The first loser hits the unique violation (409); the later ones see the committed row with another body
		// hash (422). Never a 500, and no loser leaves a session behind.
		assertThat(statuses).allSatisfy(s -> assertThat(s).isIn(409, 422));
		assertThat(statuses).contains(409);
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", m.id())).isEqualTo(1);
		assertThat(count("select count(*) from idempotency_keys where tenant_id = ?", m.id())).isEqualTo(1);
		assertPoolHealthy();
		// The service keeps working for a fresh key.
		assertThat(send(m, "fresh-after-violation").getResponse().getStatus()).isEqualTo(201);
	}
}
