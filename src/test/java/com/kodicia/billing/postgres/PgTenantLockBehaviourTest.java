package com.kodicia.billing.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.service.TenantLimitLock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the T20 tenant lock really does on PostgreSQL: the foreign-key (FOR KEY SHARE) interplay of the tenant-row
 * lock, the real length of the bounded wait, and that the application recovers after a timeout.
 */
@TestPropertySource(properties = { "kodicia.limits.lock-timeout-ms=1500",
		"spring.jpa.properties.hibernate.session_factory.statement_inspector=com.kodicia.billing.postgres.PgSqlRecorder" })
class PgTenantLockBehaviourTest extends PgIntegrationTest {

	@Autowired
	TenantLimitLock tenantLock;

	/** Inserts an api_keys row for the tenant (a foreign-key insert: FOR KEY SHARE on the tenant row). */
	private void insertApiKeyFor(Long tenantId) {
		jdbc.update("insert into api_keys (public_id, tenant_id, name, key_prefix, key_hash, created_at, updated_at) "
				+ "values (gen_random_uuid(), ?, 'fk', 'pfx', ?, now(), now())", tenantId,
				java.util.UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
	}

	/** Runs {@code work} in its own transaction on its own thread; returns when it is open, and on demand commits. */
	private final class Held implements AutoCloseable {

		private final CountDownLatch ready = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final ExecutorService pool = Executors.newSingleThreadExecutor();
		private final Future<?> done;

		Held(Runnable work) throws InterruptedException {
			done = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
				work.run();
				ready.countDown();
				try {
					release.await(15, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
		}

		void commit() throws Exception {
			release.countDown();
			done.get(10, TimeUnit.SECONDS);
		}

		@Override
		public void close() throws Exception {
			release.countDown();
			pool.shutdown();
		}
	}

	@Test
	void theTenantRowLockWaitIsBoundedByTheTimeoutWhenAnotherTransactionHoldsTheRowForUpdate() throws Exception {
		Merchant noLimits = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		try (Held holder = new Held(
				() -> jdbc.queryForList("select id from tenants where id = ? for update", noLimits.id()))) {
			long started = System.nanoTime();
			assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
					.executeWithoutResult(s -> tenantLock.acquire(noLimits.id())))
					.isInstanceOf(PessimisticLockingFailureException.class);
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
			assertThat(elapsedMs).as("PostgreSQL honours the 1500 ms hint on the tenant-row path too")
					.isBetween(1000L, 8000L);
			holder.commit();
		}
	}

	@Test
	void withoutALimitsRowAnInFlightForeignKeyInsertOfThatTenantDoesNotBlockTheTenantRowLock() throws Exception {
		Merchant noLimits = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		try (Held fkInsert = new Held(() -> insertApiKeyFor(noLimits.id()))) {
			PgSqlRecorder.SQL.clear();
			long started = System.nanoTime();
			// The FK insert holds FOR KEY SHARE on the tenants row. A plain FOR UPDATE would conflict with it; the
			// lock Hibernate renders for PESSIMISTIC_WRITE on PostgreSQL is FOR NO KEY UPDATE, which does not.
			new TransactionTemplate(transactionManager).executeWithoutResult(s -> tenantLock.acquire(noLimits.id()));
			assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(1000);
			assertThat(PgSqlRecorder.SQL).anySatisfy(sql -> assertThat(sql).contains("from tenants")
					.containsIgnoringCase("for no key update"));
			fkInsert.commit();
		}
	}

	@Test
	void withALimitsRowAnInFlightForeignKeyInsertOfTheSameTenantDoesNotBlockTheLock() throws Exception {
		Merchant withLimits = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		setLimits(withLimits, null, 10, null);
		try (Held fkInsert = new Held(() -> insertApiKeyFor(withLimits.id()))) {
			long started = System.nanoTime();
			new TransactionTemplate(transactionManager).executeWithoutResult(s -> tenantLock.acquire(withLimits.id()));
			assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(1000);
			fkInsert.commit();
		}
	}

	@Test
	void theTenantRowLockDoesNotBlockAForeignKeyInsertOfThatTenantButBlocksASecondLockHolder() throws Exception {
		Merchant noLimits = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		try (Held lock = new Held(() -> tenantLock.acquire(noLimits.id()))) {
			// Other work that merely references the tenant (FK key share) is not delayed by the lock...
			long started = System.nanoTime();
			insertApiKeyFor(noLimits.id());
			assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(1000);
			// ...but a second request for the same tenant waits for it and times out (503 path).
			assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
					.executeWithoutResult(s -> tenantLock.acquire(noLimits.id())))
					.isInstanceOf(PessimisticLockingFailureException.class);
			lock.commit();
		}
	}

	@Test
	void aLockTimeoutAnswers503AfterTheConfiguredWaitAndTheApplicationRecoversAfterRelease() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		setLimits(m, null, 10, null);
		String body = "{\"externalId\":\"o\",\"amount\":10.00,\"gatewayCode\":\"" + m.code() + "\"}";
		try (Held holder = new Held(
				() -> jdbc.queryForList("select id from tenant_limits where tenant_id = ? for update", m.id()))) {
			long started = System.nanoTime();
			MvcResult blocked = mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey())
					.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
			assertThat(blocked.getResponse().getStatus()).isEqualTo(503);
			assertThat(blocked.getResponse().getContentType()).contains("problem+json");
			assertThat(elapsedMs).as("PostgreSQL honours the 1500 ms hint: not instant, not unbounded")
					.isBetween(1000L, 8000L);
			assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", m.id())).isZero();
			holder.commit();
		}
		MvcResult after = mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey())
				.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
		assertThat(after.getResponse().getStatus()).isEqualTo(201);
	}
}
