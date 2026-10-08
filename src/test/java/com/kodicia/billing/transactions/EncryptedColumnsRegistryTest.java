package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.crypto.EncryptedColumn;
import com.kodicia.billing.crypto.EncryptedColumns;
import com.kodicia.billing.crypto.EncryptedRow;
import com.kodicia.billing.crypto.LegacyCiphertexts;
import com.kodicia.billing.gateways.domain.TenantGateway;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The registry of encrypted columns on the real schema (rolled back per test; the same assertions run on PostgreSQL
 * through PgEncryptedColumnsRegistryTest). No new Spring context: it reuses the {@link TransactionsTestSupport} one.
 * Counts are asserted as deltas against a baseline because the in-memory database is shared by the whole suite.
 */
public class EncryptedColumnsRegistryTest extends TransactionsTestSupport {

	static final String GATEWAYS = "tenant_gateways.credentials_encrypted";
	static final String WEBHOOKS = "tenant_settings.webhook_secret_encrypted";
	static final String TOKENS = "idempotency_keys.token_encrypted";

	@Autowired
	EncryptedColumns registry;

	/** Inserts one row of a table holding the given ciphertext and returns its id. */
	interface Seeder {

		long insert(String ciphertext);

		/** A row whose ciphertext is NULL, or -1 when the column is NOT NULL. */
		default long insertNull() {
			return -1;
		}
	}

	private Seeder seeder(String name) {
		return switch (name) {
			case GATEWAYS -> {
				Merchant m = merchant();
				yield ciphertext -> tenantGateways
						.saveAndFlush(TenantGateway.create(m.tenant().getId(), newGateway(), ciphertext)).getId();
			}
			case WEBHOOKS -> new Seeder() {

				@Override
				public long insert(String ciphertext) {
					TenantSettings s = TenantSettings.create(merchant().tenant().getId());
					s.rotateWebhookSecret(ciphertext);
					return settingsRepository.saveAndFlush(s).getId();
				}

				@Override
				public long insertNull() {
					return settingsRepository.saveAndFlush(TenantSettings.create(merchant().tenant().getId())).getId();
				}
			};
			case TOKENS -> {
				Merchant m = merchant();
				yield ciphertext -> {
					Seeded s = seedOpenSession(m, "5.00");
					jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
							+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
							m.tenant().getId(), m.key().getId(), UUID.randomUUID().toString(), "a".repeat(64),
							s.session().getId(), ciphertext, Timestamp.from(Instant.now()),
							Timestamp.from(Instant.now().plusSeconds(3600)));
					return jdbc.queryForObject("select id from idempotency_keys where api_key_id = ? and checkout_session_id = ?",
							Long.class, m.key().getId(), s.session().getId());
				};
			}
			default -> throw new IllegalArgumentException(name);
		};
	}

	private void forEachColumn(Consumer<EncryptedColumn> body) {
		for (String name : List.of(GATEWAYS, WEBHOOKS, TOKENS)) {
			body.accept(registry.byName(name));
		}
	}

	private long maxId(EncryptedColumn column) {
		return jdbc.queryForObject("select coalesce(max(" + column.idColumn() + "), 0) from " + column.table(),
				Long.class);
	}

	private String stored(EncryptedColumn column, long id) {
		return jdbc.queryForObject("select " + column.column() + " from " + column.table() + " where "
				+ column.idColumn() + " = ?", String.class, id);
	}

	private Long version(EncryptedColumn column, long id) {
		return jdbc.queryForObject("select version from " + column.table() + " where " + column.idColumn() + " = ?",
				Long.class, id);
	}

	private String legacy() {
		return LegacyCiphertexts.encrypt(LegacyCiphertexts.TEST_KEY, "legacy-plain-" + UUID.randomUUID());
	}

	// ---- the registry itself ----

	@Test
	void everyKnownEncryptedColumnIsRegisteredExactlyOnce() {
		assertThat(registry.all()).extracting(EncryptedColumn::name)
				.containsExactlyInAnyOrder(GATEWAYS, WEBHOOKS, TOKENS).doesNotHaveDuplicates();
		EncryptedColumn gateways = registry.byName(GATEWAYS);
		assertThat(gateways.table()).isEqualTo("tenant_gateways");
		assertThat(gateways.column()).isEqualTo("credentials_encrypted");
		assertThat(gateways.idColumn()).isEqualTo("id");
		assertThat(gateways.versioned()).isTrue();
		assertThat(registry.byName(WEBHOOKS).versioned()).isTrue();
		assertThat(registry.byName(TOKENS).versioned()).isFalse();
		forEachColumn(c -> assertThat(c.writers()).isNotEmpty());
		assertThat(registry.declaredWriters()).contains(
				"com.kodicia.billing.gateways.service.TenantGatewayService",
				"com.kodicia.billing.configurations.usecase.RotateWebhookSecret",
				"com.kodicia.billing.transactions.service.IdempotentCheckoutSessions");
	}

	@Test
	void anUnknownColumnNameIsRejected() {
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> registry.byName("nope.nope"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	// ---- counts ----

	@Test
	void countsPerKeyIdAreExactIncludingLegacyAndUnknownAndIgnoreNullRows() {
		forEachColumn(column -> {
			Seeder seeder = seeder(column.name());
			Map<String, Long> before = column.countByKeyId(List.of("k0", "k1", "k2"));
			Map<String, Long> beforeNarrow = column.countByKeyId(List.of("k0"));
			for (int i = 0; i < 2; i++) {
				seeder.insert(legacy());
			}
			seeder.insert("k0.QUJDREVGRw==");
			for (int i = 0; i < 3; i++) {
				seeder.insert("k1.QUJDREVGRw==");
			}
			seeder.insert("k9.QUJDREVGRw==");
			seeder.insert("zz.QUJDREVGRw==");
			seeder.insert("not.base64!!");
			long nullRow = seeder.insertNull();

			Map<String, Long> after = column.countByKeyId(List.of("k0", "k1", "k2"));

			assertThat(after.keySet()).containsExactly("k0", "k1", "k2", "legacy", "unknown");
			assertThat(after.get("legacy") - before.get("legacy")).as(column.name()).isEqualTo(2);
			assertThat(after.get("k0") - before.get("k0")).as(column.name()).isEqualTo(1);
			assertThat(after.get("k1") - before.get("k1")).as(column.name()).isEqualTo(3);
			assertThat(after.get("k2") - before.get("k2")).as(column.name()).isZero();
			assertThat(after.get("unknown") - before.get("unknown")).as(column.name()).isEqualTo(3);
			if (nullRow > 0) {
				assertThat(stored(column, nullRow)).isNull();
			}
			// Asking with fewer known ids moves the rows of the missing ids to "unknown".
			Map<String, Long> narrow = column.countByKeyId(List.of("k0"));
			assertThat(narrow.keySet()).containsExactly("k0", "legacy", "unknown");
			assertThat(narrow.get("unknown") - beforeNarrow.get("unknown")).as(column.name()).isEqualTo(6);
		});
	}

	// ---- batches ----

	@Test
	void nextBatchReturnsRowsNotUnderTheActiveKeyOrderedByIdWithLimitAndPaging() {
		forEachColumn(column -> {
			Seeder seeder = seeder(column.name());
			long floor = maxId(column);
			List<Long> expected = new ArrayList<>();
			expected.add(seeder.insert(legacy()));
			seeder.insert("k1.QUJDREVGRw==");
			expected.add(seeder.insert("k0.QUJDREVGRw=="));
			seeder.insertNull();
			expected.add(seeder.insert("k9.QUJDREVGRw=="));
			seeder.insert("k1.QUJDREVGRw==");
			expected.add(seeder.insert(legacy()));

			List<EncryptedRow> all = column.nextBatch("k1", floor, 100);
			assertThat(all).extracting(EncryptedRow::id).containsExactlyElementsOf(expected);

			List<EncryptedRow> firstTwo = column.nextBatch("k1", floor, 2);
			assertThat(firstTwo).extracting(EncryptedRow::id).containsExactlyElementsOf(expected.subList(0, 2));
			List<EncryptedRow> rest = column.nextBatch("k1", firstTwo.get(1).id(), 100);
			assertThat(rest).extracting(EncryptedRow::id).containsExactlyElementsOf(expected.subList(2, 4));
			assertThat(column.nextBatch("k1", expected.get(3), 100)).isEmpty();

			EncryptedRow first = all.get(0);
			assertThat(first.ciphertext()).isEqualTo(stored(column, first.id()));
			if (column.versioned()) {
				assertThat(first.version()).isEqualTo(version(column, first.id()));
			}
			else {
				assertThat(first.version()).isNull();
			}
			// With k0 active the legacy rows and the k1/k9 rows are pending; the k0 row is not.
			assertThat(column.nextBatch("k0", floor, 100)).extracting(EncryptedRow::id)
					.doesNotContain(expected.get(1)).contains(expected.get(0), expected.get(2), expected.get(3));
		});
	}

	@Test
	void nextBatchClaimedReturnsTheSameRowsAsNextBatchInsideATransaction() {
		forEachColumn(column -> {
			Seeder seeder = seeder(column.name());
			long floor = maxId(column);
			long a = seeder.insert(legacy());
			seeder.insert("k1.QUJDREVGRw==");
			long b = seeder.insert("k0.QUJDREVGRw==");

			assertThat(column.nextBatchClaimed("k1", floor, 10)).extracting(EncryptedRow::id).containsExactly(a, b);
		});
	}

	// ---- conditional replace ----

	@Test
	void replaceIfUnchangedWritesOnceAndAStaleExpectationLoses() {
		forEachColumn(column -> {
			Seeder seeder = seeder(column.name());
			long floor = maxId(column);
			long id = seeder.insert(legacy());
			EncryptedRow row = column.nextBatch("k1", floor, 10).get(0);
			assertThat(row.id()).isEqualTo(id);
			Long versionBefore = column.versioned() ? version(column, id) : null;

			assertThat(column.replaceIfUnchanged(row, "k1.AAAA")).as(column.name()).isTrue();

			assertThat(stored(column, id)).isEqualTo("k1.AAAA");
			if (column.versioned()) {
				assertThat(version(column, id)).isEqualTo(versionBefore + 1);
			}
			// The same (now stale) expectation cannot overwrite again, and nothing changes.
			assertThat(column.replaceIfUnchanged(row, "k1.BBBB")).isFalse();
			assertThat(stored(column, id)).isEqualTo("k1.AAAA");
			// A row already under the active key no longer shows up as pending.
			assertThat(column.nextBatch("k1", floor, 10)).isEmpty();
		});
	}

	@Test
	void aConcurrentNormalChangeWinsOverTheReEncryption() {
		forEachColumn(column -> {
			Seeder seeder = seeder(column.name());
			long floor = maxId(column);
			long id = seeder.insert(legacy());
			EncryptedRow row = column.nextBatch("k1", floor, 10).get(0);

			// A normal request replaces the secret between the read and the write.
			String replacement = "k0.REPLACEDBYAREQUEST";
			if (column.versioned()) {
				jdbc.update("update " + column.table() + " set " + column.column() + " = ?, version = version + 1 where "
						+ column.idColumn() + " = ?", replacement, id);
			}
			else {
				jdbc.update("update " + column.table() + " set " + column.column() + " = ? where " + column.idColumn()
						+ " = ?", replacement, id);
			}

			assertThat(column.replaceIfUnchanged(row, "k1.STALEDATA")).as(column.name()).isFalse();
			assertThat(stored(column, id)).isEqualTo(replacement);
		});
	}

	@Test
	void aVersionedRowRewrittenWithTheSameValueButABumpedVersionStillConflicts() {
		for (String name : List.of(GATEWAYS, WEBHOOKS)) {
			EncryptedColumn column = registry.byName(name);
			Seeder seeder = seeder(name);
			long floor = maxId(column);
			long id = seeder.insert(legacy());
			EncryptedRow row = column.nextBatch("k1", floor, 10).get(0);
			jdbc.update("update " + column.table() + " set version = version + 1 where " + column.idColumn() + " = ?",
					id);

			assertThat(column.replaceIfUnchanged(row, "k1.AAAA")).isFalse();
		}
	}

	@Test
	void theTokenColumnComparesAndSwapsOnTheOldCiphertext() {
		EncryptedColumn column = registry.byName(TOKENS);
		Seeder seeder = seeder(TOKENS);
		long floor = maxId(column);
		String original = legacy();
		long id = seeder.insert(original);
		EncryptedRow row = column.nextBatch("k1", floor, 10).get(0);

		assertThat(row.id()).isEqualTo(id);
		assertThat(row.ciphertext()).isEqualTo(original);
		assertThat(column.replaceIfUnchanged(new EncryptedRow(id, null, "different"), "k1.AAAA")).isFalse();
		assertThat(stored(column, id)).isEqualTo(original);
		assertThat(column.replaceIfUnchanged(row, "k1.AAAA")).isTrue();
	}

	@Test
	void anUpdateOfAMissingRowReportsAConflictInsteadOfThrowing() {
		forEachColumn(column -> assertThat(
				column.replaceIfUnchanged(new EncryptedRow(Long.MAX_VALUE - 7, column.versioned() ? 0L : null, "x"), "k1.A"))
						.isFalse());
	}

	@Test
	void rowsNeverPrintTheirCiphertext() {
		EncryptedRow row = new EncryptedRow(7, 3L, "k1.SENTINELCIPHERTEXT");

		assertThat(row.toString()).doesNotContain("SENTINELCIPHERTEXT").contains("7");
	}
}
