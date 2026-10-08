package com.kodicia.billing.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.crypto.EncryptedColumn;
import com.kodicia.billing.crypto.EncryptedColumns;
import com.kodicia.billing.crypto.EncryptedRow;
import com.kodicia.billing.crypto.LegacyCiphertexts;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code nextBatchClaimed} (FOR UPDATE SKIP LOCKED) with two real transactions on PostgreSQL: while one holds the
 * locks of its batch, the other gets the next, disjoint rows and never blocks. Rows are committed and removed again by
 * the base class (it deletes the idempotency keys and sessions of every tenant the test created).
 */
class PgEncryptedColumnsLockingTest extends PgIntegrationTest {

	@Autowired
	EncryptedColumns registry;
	@Autowired
	CheckoutSessionRepository sessions;

	private static Set<Long> ids(List<EncryptedRow> rows) {
		return new HashSet<>(rows.stream().map(EncryptedRow::id).toList());
	}

	@Test
	void aSecondTransactionSkipsTheRowsLockedByTheFirstAndNeverBlocks() throws Exception {
		Merchant m = merchant();
		EncryptedColumn column = registry.byName("idempotency_keys.token_encrypted");
		long floor = jdbc.queryForObject("select coalesce(max(id), 0) from idempotency_keys", Long.class);
		for (int i = 0; i < 10; i++) {
			String token = "chk_" + UUID.randomUUID();
			CheckoutSession session = sessions.saveAndFlush(CheckoutSession.create(m.id(), m.key().getId(),
					m.tenantGateway().getId(), "order-" + i, new BigDecimal("5.00"), "d", Map.of(),
					ApiKeySecrets.hash(token), Instant.now().plusSeconds(900), Instant.now()));
			jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
					+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
					m.id(), m.key().getId(), UUID.randomUUID().toString(), "a".repeat(64), session.getId(),
					LegacyCiphertexts.encrypt(LegacyCiphertexts.TEST_KEY, "t" + i), Timestamp.from(Instant.now()),
					Timestamp.from(Instant.now().plusSeconds(3600)));
		}
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		Future<Set<Long>> workerA = pool.submit(() -> tx.execute(s -> {
			Set<Long> mine = ids(column.nextBatchClaimed("k1", floor, 4));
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

		Set<Long> b = tx.execute(s -> ids(column.nextBatchClaimed("k1", floor, 4)));
		release.countDown();
		Set<Long> a = workerA.get(10, TimeUnit.SECONDS);
		pool.shutdownNow();

		assertThat(a).hasSize(4);
		assertThat(b).hasSize(4).doesNotContainAnyElementsOf(a);
	}
}
