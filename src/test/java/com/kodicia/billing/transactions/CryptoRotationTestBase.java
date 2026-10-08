package com.kodicia.billing.transactions;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.crypto.EncryptedColumn;
import com.kodicia.billing.crypto.EncryptedColumns;
import com.kodicia.billing.crypto.EncryptedRow;
import com.kodicia.billing.crypto.LegacyCiphertexts;
import com.kodicia.billing.crypto.ReencryptionExecutor;
import com.kodicia.billing.crypto.RotationRunRepository;
import com.kodicia.billing.crypto.RotationRunService;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.outbox.OutboxWorker;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Shared fixtures of the key rotation tests (API and job). Same Spring context as every other
 * {@link TransactionsTestSupport} test: it adds no annotation. The default application cipher has ONE key (k0, the test
 * {@code GATEWAY_CREDENTIALS_KEY}) active; rotation to a second key is driven with hand-built beans over the real
 * columns, repositories and transaction manager.
 */
abstract class CryptoRotationTestBase extends TransactionsTestSupport {

	static final String GATEWAYS = "tenant_gateways.credentials_encrypted";
	static final String WEBHOOKS = "tenant_settings.webhook_secret_encrypted";
	static final String TOKENS = "idempotency_keys.token_encrypted";
	static final List<String> COLUMNS = List.of(GATEWAYS, WEBHOOKS, TOKENS);

	static final String KEY0 = LegacyCiphertexts.TEST_KEY;
	static final String KEY1 = Base64.getEncoder()
			.encodeToString("rotation-test-key-k1-0123456789a".getBytes(StandardCharsets.UTF_8));

	@Autowired
	EncryptedColumns registry;
	@Autowired
	RotationRunRepository rotationRuns;
	@Autowired
	RotationRunService rotation;
	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository outboxJobs;
	@Autowired
	org.springframework.transaction.PlatformTransactionManager txManager;
	@Autowired
	Clock clock;

	final List<Merchant> createdMerchants = new ArrayList<>();

	/** The application's own cipher shape but with k1 ACTIVE and k0 still readable (what the operator configures). */
	CredentialsCipher cipherK1() {
		return new CredentialsCipher(KEY0, "k1:" + KEY1, "k1");
	}

	CredentialsCipher cipherK0() {
		return new CredentialsCipher(KEY0);
	}

	ReencryptionExecutor executor(CredentialsCipher cipher) {
		return executor(cipher, registry);
	}

	ReencryptionExecutor executor(CredentialsCipher cipher, EncryptedColumns columns) {
		return new ReencryptionExecutor(cipher, columns, rotationRuns, (PlatformTransactionManager) txManager, jdbc,
				clock);
	}

	RotationRunService service(CredentialsCipher cipher) {
		return new RotationRunService(cipher, registry, rotationRuns, outbox, txManager, clock);
	}

	Merchant tracked() {
		Merchant m = merchant();
		createdMerchants.add(m);
		return m;
	}

	Merchant trackedWithAdapter() {
		Merchant m = merchantWithAdapter();
		createdMerchants.add(m);
		return m;
	}

	/** Inserts one row holding {@code ciphertext} in the column and returns its id. */
	long seed(String columnName, String ciphertext) {
		return switch (columnName) {
			case GATEWAYS -> tenantGateways.saveAndFlush(
					TenantGateway.create(tracked().tenant().getId(), newGateway(), ciphertext)).getId();
			case WEBHOOKS -> {
				TenantSettings s = TenantSettings.create(tracked().tenant().getId());
				s.rotateWebhookSecret(ciphertext);
				yield settingsRepository.saveAndFlush(s).getId();
			}
			case TOKENS -> {
				Merchant m = tracked();
				Seeded s = seedOpenSession(m, "5.00");
				jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
						+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
						m.tenant().getId(), m.key().getId(), UUID.randomUUID().toString(), "a".repeat(64),
						s.session().getId(), ciphertext, Timestamp.from(Instant.now()),
						Timestamp.from(Instant.now().plusSeconds(3600)));
				yield jdbc.queryForObject("select id from idempotency_keys where api_key_id = ? and checkout_session_id = ?",
						Long.class, m.key().getId(), s.session().getId());
			}
			default -> throw new IllegalArgumentException(columnName);
		};
	}

	EncryptedColumn column(String name) {
		return registry.byName(name);
	}

	String stored(String columnName, long id) {
		EncryptedColumn c = column(columnName);
		return jdbc.queryForObject("select " + c.column() + " from " + c.table() + " where " + c.idColumn() + " = ?",
				String.class, id);
	}

	long versionOf(String columnName, long id) {
		EncryptedColumn c = column(columnName);
		if (!c.versioned()) {
			return 0;
		}
		return jdbc.queryForObject("select version from " + c.table() + " where " + c.idColumn() + " = ?", Long.class, id);
	}

	/** What a normal request would do: replace the stored value (bumping the version where the table has one). */
	void normalUpdate(String columnName, long id, String ciphertext) {
		EncryptedColumn c = column(columnName);
		jdbc.update("update " + c.table() + " set " + c.column() + " = ?" + (c.versioned() ? ", version = version + 1" : "")
				+ " where " + c.idColumn() + " = ?", ciphertext, id);
	}

	/** Rows of the column that are not under {@code activeKeyId} (legacy, other keys, unknown) right now. */
	long pending(String columnName, String activeKeyId, Collection<String> knownIds) {
		return column(columnName).countByKeyId(knownIds).entrySet().stream()
				.filter(e -> !e.getKey().equals(activeKeyId)).mapToLong(Map.Entry::getValue).sum();
	}

	String legacy(String plaintext) {
		return LegacyCiphertexts.encrypt(KEY0, plaintext);
	}

	/** Makes every pending REENCRYPT job due now (its deferral delay is real time, tests do not wait). */
	void makeReencryptDue() {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = 'REENCRYPT' and status = 'PENDING'",
				Timestamp.from(Instant.now().minusSeconds(1)));
	}

	/** A column that behaves exactly like {@code delegate} unless a test overrides one operation. */
	static class DelegatingColumn implements EncryptedColumn {

		final EncryptedColumn delegate;

		DelegatingColumn(EncryptedColumn delegate) {
			this.delegate = delegate;
		}

		@Override
		public String table() {
			return delegate.table();
		}

		@Override
		public String idColumn() {
			return delegate.idColumn();
		}

		@Override
		public String column() {
			return delegate.column();
		}

		@Override
		public boolean versioned() {
			return delegate.versioned();
		}

		@Override
		public Set<Class<?>> writers() {
			return delegate.writers();
		}

		@Override
		public Map<String, Long> countByKeyId(Collection<String> knownKeyIds) {
			return delegate.countByKeyId(knownKeyIds);
		}

		@Override
		public List<EncryptedRow> nextBatch(String activeKeyId, long afterId, int limit) {
			return delegate.nextBatch(activeKeyId, afterId, limit);
		}

		@Override
		public List<EncryptedRow> nextBatchClaimed(String activeKeyId, long afterId, int limit) {
			return delegate.nextBatchClaimed(activeKeyId, afterId, limit);
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			return delegate.replaceIfUnchanged(expected, newCiphertext);
		}
	}

	/** The registry with {@code replacement} standing in for the real column of the same name. */
	EncryptedColumns registryWith(EncryptedColumn replacement) {
		List<EncryptedColumn> all = new ArrayList<>();
		for (EncryptedColumn c : registry.all()) {
			all.add(c.name().equals(replacement.name()) ? replacement : c);
		}
		return new EncryptedColumns(all);
	}

	/** Removes every row the committed tests created (a transactional test is rolled back by the framework instead). */
	@AfterEach
	void removeCommittedRotationData() {
		if (TestTransaction.isActive()) {
			return;
		}
		jdbc.update("delete from outbox_jobs");
		jdbc.update("delete from crypto_rotation_runs");
		for (Merchant m : createdMerchants) {
			Long id = m.tenant().getId();
			List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
					Long.class, id);
			jdbc.update("delete from idempotency_keys where tenant_id = ?", id);
			jdbc.update("delete from transactions where tenant_id = ?", id);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", id);
			jdbc.update("delete from tenant_limits where tenant_id = ?", id);
			jdbc.update("delete from tenant_settings where tenant_id = ?", id);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", id);
			jdbc.update("delete from api_keys where tenant_id = ?", id);
			jdbc.update("delete from tenants where id = ?", id);
			gatewayIds.forEach(g -> jdbc.update("delete from gateways where id = ?", g));
			jdbc.update("delete from gateways where id = ?", m.gateway().getId());
		}
		createdMerchants.clear();
	}
}
