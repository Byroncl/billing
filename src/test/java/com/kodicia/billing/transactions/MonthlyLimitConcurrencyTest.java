package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.TransactionStatus;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T20: monthly limits are enforced under a per-tenant pessimistic lock. Real threads and real commits (the class is
 * NOT_SUPPORTED, every row it creates is deleted afterwards).
 *
 * <p>Semantics under test: the monthly count and amount limits count PENDING and APPROVED TRANSACTIONS, not checkout
 * sessions. Creating a session only checks the limits early (usage already at the limit is refused with 422, but a
 * session never consumes quota); the quota is consumed, and the limit can only be broken, when a session is PAID
 * ({@code PaymentService.open}). Both entry points take the lock at the start of their database transaction.
 *
 * <p>Verified on H2 only: PostgreSQL behaviour of the lock is not verified (T18).
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class MonthlyLimitConcurrencyTest extends TransactionsTestSupport {

	private static final String PAY = "/api/v1/checkout/session/pay";

	@Autowired
	PlatformTransactionManager transactionManager;

	private final List<Merchant> created = new ArrayList<>();

	private Merchant newMerchant() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
		created.add(m);
		return m;
	}

	@AfterEach
	void cleanUp() {
		jdbc.update("delete from outbox_jobs");
		for (Merchant m : created) {
			Long tenantId = m.tenant().getId();
			List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
					Long.class, tenantId);
			jdbc.update("delete from idempotency_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from transactions where tenant_id = ?", tenantId);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_limits where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
			jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from tenants where id = ?", tenantId);
			gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
		}
	}

	private MvcResult create(Merchant m, String amount, String idempotencyKey) throws Exception {
		var request = post(SESSIONS).header(KEY_HEADER, m.apiKey()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"externalId\":\"race\",\"amount\":" + amount + ",\"gatewayCode\":\"" + m.code() + "\"}");
		if (idempotencyKey != null) {
			request = request.header("Idempotency-Key", idempotencyKey);
		}
		return mvc.perform(request).andReturn();
	}

	private MvcResult pay(String token) throws Exception {
		return mvc.perform(post(PAY).headers(widgetHeaders(token))).andReturn();
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	/** Runs {@code n} tasks at the same instant on real threads and returns their results in task order. */
	private List<MvcResult> raceAll(List<Callable<MvcResult>> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		CountDownLatch ready = new CountDownLatch(tasks.size());
		CountDownLatch go = new CountDownLatch(1);
		List<Future<MvcResult>> futures = new ArrayList<>();
		for (Callable<MvcResult> task : tasks) {
			futures.add(pool.submit(() -> {
				ready.countDown();
				go.await();
				return task.call();
			}));
		}
		ready.await();
		go.countDown();
		List<MvcResult> results = new ArrayList<>();
		for (Future<MvcResult> f : futures) {
			results.add(f.get(60, TimeUnit.SECONDS));
		}
		pool.shutdown();
		return results;
	}

	private static long statusCount(List<MvcResult> results, int status) {
		return results.stream().filter(r -> r.getResponse().getStatus() == status).count();
	}

	/** A thread holding the tenant's lock row inside an open transaction until {@link #release()}. */
	private final class LockHolder {

		private final CountDownLatch locked = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final ExecutorService pool = Executors.newSingleThreadExecutor();
		private final Future<?> future;

		LockHolder(Long tenantId, boolean limitsRow) throws InterruptedException {
			TransactionTemplate tx = new TransactionTemplate(transactionManager);
			future = pool.submit(() -> tx.executeWithoutResult(s -> {
				if (limitsRow) {
					jdbc.queryForList("select id from tenant_limits where tenant_id = ? for update", tenantId);
				}
				else {
					jdbc.queryForList("select id from tenants where id = ? for update", tenantId);
				}
				locked.countDown();
				try {
					release.await(60, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
		}

		void release() throws Exception {
			release.countDown();
			future.get(10, TimeUnit.SECONDS);
			pool.shutdown();
		}
	}

	private static Future<MvcResult> async(ExecutorService pool, Callable<MvcResult> task) {
		return pool.submit(task);
	}

	// ---- the quota can never be exceeded: pay -------------------------------------------------------------

	@Test
	void concurrentPaymentsAtTheMonthlyCountLimitSucceedExactlyLimitTimes() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 3, null);
		int n = 8;
		List<String> tokens = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			tokens.add(seedOpenSession(m, "10.00").token());
		}
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		tokens.forEach(t -> tasks.add(() -> pay(t)));

		List<MvcResult> results = raceAll(tasks);

		assertThat(statusCount(results, 200)).isEqualTo(3);
		assertThat(statusCount(results, 422)).isEqualTo(n - 3);
		Long tenantId = m.tenant().getId();
		assertThat(count("select count(*) from transactions where tenant_id = ?", tenantId)).isEqualTo(3);
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ? and status = 'COMPLETED'",
				tenantId)).isEqualTo(3);
		// A rejected payment leaves nothing behind: its session stays OPEN and no job was queued for it.
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ? and status = 'OPEN'", tenantId))
				.isEqualTo(n - 3);
		assertThat(count("select count(*) from outbox_jobs")).isEqualTo(3);
	}

	@Test
	void concurrentPaymentsAtTheMonthlyAmountLimitNeverExceedIt() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, null, "30.00");
		int n = 8;
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			String token = seedOpenSession(m, "10.00").token();
			tasks.add(() -> pay(token));
		}

		List<MvcResult> results = raceAll(tasks);

		assertThat(statusCount(results, 200)).isEqualTo(3);
		assertThat(statusCount(results, 422)).isEqualTo(n - 3);
		Long tenantId = m.tenant().getId();
		assertThat(count("select count(*) from transactions where tenant_id = ?", tenantId)).isEqualTo(3);
		assertThat(jdbc.queryForObject("select sum(amount) from transactions where tenant_id = ?",
				java.math.BigDecimal.class, tenantId)).isEqualByComparingTo("30.00");
	}

	@Test
	void concurrentPaymentsWithUnevenAmountsStopBeforeTheAmountLimit() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, null, "25.00");
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			String token = seedOpenSession(m, "10.00").token();
			tasks.add(() -> pay(token));
		}

		List<MvcResult> results = raceAll(tasks);

		// 10 + 10 fit, the third (30 > 25) never does.
		assertThat(statusCount(results, 200)).isEqualTo(2);
		assertThat(statusCount(results, 422)).isEqualTo(4);
		assertThat(count("select count(*) from transactions where tenant_id = ?", m.tenant().getId())).isEqualTo(2);
	}

	@Test
	void concurrentPaymentsOfTheSameSessionOpenExactlyOneTransaction() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 50, null);
		String token = seedOpenSession(m, "10.00").token();
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			tasks.add(() -> pay(token));
		}

		List<MvcResult> results = raceAll(tasks);

		assertThat(statusCount(results, 200)).isEqualTo(1);
		assertThat(statusCount(results, 410)).isEqualTo(5);
		assertThat(count("select count(*) from transactions where tenant_id = ?", m.tenant().getId())).isEqualTo(1);
	}

	// ---- session creation ---------------------------------------------------------------------------------

	@Test
	void concurrentCreationsWithUsageAtTheCountLimitAreAllRefusedAndLeaveNoSession() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 3, null);
		for (int i = 0; i < 3; i++) {
			seedTransaction(m, "used-" + i, "10.00", TransactionStatus.APPROVED, Instant.now());
		}
		long sessionsBefore = count("select count(*) from checkout_sessions where tenant_id = ?", m.tenant().getId());
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			tasks.add(() -> create(m, "10.00", null));
		}

		List<MvcResult> results = raceAll(tasks);

		assertThat(statusCount(results, 422)).isEqualTo(8);
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", m.tenant().getId()))
				.isEqualTo(sessionsBefore);
	}

	@Test
	void concurrentCreationsWithUsageAtTheAmountLimitAreAllRefusedEvenWithIdempotencyKeys() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, null, "30.00");
		for (int i = 0; i < 3; i++) {
			seedTransaction(m, "used-" + i, "10.00", TransactionStatus.PENDING, Instant.now());
		}
		long sessionsBefore = count("select count(*) from checkout_sessions where tenant_id = ?", m.tenant().getId());
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			String key = "k-" + i;
			tasks.add(() -> create(m, "10.00", key));
		}

		List<MvcResult> results = raceAll(tasks);

		assertThat(statusCount(results, 422)).isEqualTo(8);
		assertThat(count("select count(*) from checkout_sessions where tenant_id = ?", m.tenant().getId()))
				.isEqualTo(sessionsBefore);
		assertThat(count("select count(*) from idempotency_keys where tenant_id = ?", m.tenant().getId())).isZero();
	}

	@Test
	void sessionsDoNotConsumeQuotaSoCreationsBelowTheLimitAllSucceed() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 3, null);
		seedTransaction(m, "used", "10.00", TransactionStatus.APPROVED, Instant.now());
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			tasks.add(() -> create(m, "10.00", null));
		}

		List<MvcResult> results = raceAll(tasks);

		// Documented interpretation: only transactions count, so six sessions are fine; paying them is what is capped.
		assertThat(statusCount(results, 201)).isEqualTo(6);
	}

	@Test
	void creationsRacingPaymentsNeverLetTheLimitBeBroken() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 2, null);
		List<Callable<MvcResult>> tasks = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			String token = seedOpenSession(m, "10.00").token();
			tasks.add(() -> pay(token));
			tasks.add(() -> create(m, "10.00", null));
		}

		List<MvcResult> results = raceAll(tasks);

		Long tenantId = m.tenant().getId();
		assertThat(count("select count(*) from transactions where tenant_id = ?", tenantId)).isEqualTo(2);
		for (MvcResult r : results) {
			assertThat(r.getResponse().getStatus()).isIn(200, 201, 422);
		}
	}

	// ---- the lock is really taken at the start of each transaction ----------------------------------------

	private void assertBlockedUntilReleased(LockHolder holder, Callable<MvcResult> request, int expectedStatus)
			throws Exception {
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<MvcResult> pending = async(pool, request);
			Thread.sleep(700);
			assertThat(pending.isDone()).as("the request waits for the tenant lock").isFalse();
			holder.release();
			assertThat(pending.get(20, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(expectedStatus);
		}
		finally {
			pool.shutdown();
		}
	}

	@Test
	void sessionCreationWaitsForTheTenantsLimitsRow() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 10, null);
		LockHolder holder = new LockHolder(m.tenant().getId(), true);
		assertBlockedUntilReleased(holder, () -> create(m, "10.00", null), 201);
	}

	@Test
	void idempotentSessionCreationWaitsForTheSameLockBeforeTouchingItsKey() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 10, null);
		LockHolder holder = new LockHolder(m.tenant().getId(), true);
		assertBlockedUntilReleased(holder, () -> create(m, "10.00", "waits"), 201);
		assertThat(count("select count(*) from idempotency_keys where tenant_id = ?", m.tenant().getId()))
				.isEqualTo(1);
	}

	@Test
	void paymentWaitsForTheTenantsLimitsRow() throws Exception {
		Merchant m = newMerchant();
		setLimits(m, null, 10, null);
		String token = seedOpenSession(m, "10.00").token();
		LockHolder holder = new LockHolder(m.tenant().getId(), true);
		assertBlockedUntilReleased(holder, () -> pay(token), 200);
	}

	@Test
	void withoutALimitsRowSessionCreationAndPaymentWaitForTheTenantRow() throws Exception {
		Merchant m = newMerchant();
		String token = seedOpenSession(m, "10.00").token();
		LockHolder holder = new LockHolder(m.tenant().getId(), false);
		assertBlockedUntilReleased(holder, () -> create(m, "10.00", null), 201);

		LockHolder second = new LockHolder(m.tenant().getId(), false);
		assertBlockedUntilReleased(second, () -> pay(token), 200);
	}

	@Test
	void requestsOfAnotherTenantAreNotBlockedWhileATenantLockIsHeld() throws Exception {
		Merchant a = newMerchant();
		Merchant b = newMerchant();
		Merchant c = newMerchant(); // no limits row: locks its tenant row
		setLimits(a, null, 10, null);
		setLimits(b, null, 10, null);
		String bToken = seedOpenSession(b, "10.00").token();
		String cToken = seedOpenSession(c, "10.00").token();
		LockHolder holder = new LockHolder(a.tenant().getId(), true);
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			Future<MvcResult> blockedA = async(pool, () -> create(a, "10.00", null));
			Future<MvcResult> bCreate = async(pool, () -> create(b, "10.00", null));
			Future<MvcResult> bPay = async(pool, () -> pay(bToken));
			Future<MvcResult> cPay = async(pool, () -> pay(cToken));

			// B and C complete in bounded time while A's lock is still held...
			assertThat(bCreate.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
			assertThat(bPay.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
			assertThat(cPay.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
			// ...and A is still waiting, so the holder really holds the lock.
			assertThat(blockedA.isDone()).isFalse();
			holder.release();
			assertThat(blockedA.get(20, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
		}
		finally {
			pool.shutdown();
		}
	}
}
