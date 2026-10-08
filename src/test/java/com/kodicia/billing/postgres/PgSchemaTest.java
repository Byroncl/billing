package com.kodicia.billing.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/** Schema level behaviour on real PostgreSQL: migrations, validation, JSON columns, constraints and cascades. */
class PgSchemaTest extends PgIntegrationTest {

	@Autowired
	Environment environment;
	@Autowired
	CheckoutSessionRepository sessions;
	@Autowired
	TransactionRepository transactions;
	@Autowired
	TenantSettingsRepository settings;

	@Test
	void allMigrationsAppliedOnAnEmptyDatabaseAndHibernateValidatesTheSchema() {
		List<Map<String, Object>> history = jdbc.queryForList(
				"select version, success from flyway_schema_history where version is not null order by installed_rank");
		// V28 and V29 are reserved for the refunds work of another line of work: V30 (T40b2, the audit trail learns the role
		// actions) is numbered above them on purpose, so the applied list is 1..27 and 30 until refunds lands (then 1..30).
		assertThat(history).hasSize(28).allSatisfy(row -> assertThat(row.get("success")).isEqualTo(true));
		assertThat(history).extracting(row -> row.get("version"))
				.containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "25", "26", "27", "30");
		// The context only starts when ddl-auto=validate accepts every mapped entity against the migrated schema.
		assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
		assertThat(jdbc.queryForObject("select version()", String.class)).contains("PostgreSQL 16");
	}

	@Test
	void reportIndexesOfV11AndV14Exist() {
		List<String> indexes = jdbc.queryForList(
				"select indexname from pg_indexes where tablename = 'transactions' order by indexname", String.class);
		assertThat(indexes).contains("idx_transactions_tenant_status_created_at",
				"idx_transactions_tenant_gateway_created_at", "idx_transactions_created_at_status");
	}

	@Test
	void metadataColumnsAreJsonAndRoundTripNestedValuesOnSessionsAndTransactions() {
		assertThat(jdbc.queryForList("select table_name || '.' || column_name || ':' || data_type from "
				+ "information_schema.columns where column_name in ('metadata', 'payload') and table_schema = 'public' "
				+ "order by 1", String.class)).containsExactly("checkout_sessions.metadata:json",
						"outbox_jobs.payload:json", "transactions.metadata:json");

		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		Map<String, Object> metadata = new LinkedHashMap<>();
		metadata.put("plan", "pro");
		metadata.put("count", 7);
		metadata.put("ratio", 1.5);
		metadata.put("paid", true);
		metadata.put("nothing", null);
		metadata.put("text", "ñandú \"quoted\" \\ backslash ✓ 日本語");
		metadata.put("list", List.of(1, "two", Map.of("three", 3)));
		metadata.put("nested", Map.of("a", Map.of("b", List.of("c"))));
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

		CheckoutSession session = sessions.saveAndFlush(CheckoutSession.create(m.id(), m.key().getId(), m.tenantGateway().getId(),
				"order-json", new BigDecimal("12.34"), "json", metadata, "hash-" + UUID.randomUUID(),
				now.plusSeconds(900), now));
		CheckoutSession noMetadata = sessions.saveAndFlush(CheckoutSession.create(m.id(), m.key().getId(), m.tenantGateway().getId(),
				"order-null", new BigDecimal("1.00"), null, null, "hash-" + UUID.randomUUID(), now.plusSeconds(900),
				now));
		Transaction tx = transactions.saveAndFlush(Transaction.create(m.id(), m.tenantGateway().getId(),
				session.getId(), "order-json", new BigDecimal("12.34"), "json", metadata, now));

		// A fresh load (no persistence context in this test) reads the JSON back from PostgreSQL.
		Map<String, Object> sessionBack = sessions.findById(session.getId()).orElseThrow().getMetadata();
		Map<String, Object> txBack = transactions.findById(tx.getId()).orElseThrow().getMetadata();
		assertThat(sessionBack).isEqualTo(metadata);
		assertThat(txBack).isEqualTo(metadata);
		assertThat(sessions.findById(noMetadata.getId()).orElseThrow().getMetadata()).isNull();
		// And the stored text really is JSON (queryable with the json operators).
		assertThat(jdbc.queryForObject("select metadata ->> 'plan' from transactions where id = ?", String.class,
				tx.getId())).isEqualTo("pro");
		assertThat(jdbc.queryForObject("select metadata -> 'nested' -> 'a' -> 'b' ->> 0 from checkout_sessions "
				+ "where id = ?", String.class, session.getId())).isEqualTo("c");
	}

	@Test
	void uniqueConstraintsRejectDuplicatesWithTheSameExceptionAsH2() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		Tenant t = m.tenant();
		assertThatThrownBy(() -> tenants.saveAndFlush(
				Tenant.create("Other", t.getSlug(), null, null, UUID.randomUUID() + "@t.com")))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> tenants.saveAndFlush(
				Tenant.create("Other", "slug-" + UUID.randomUUID(), null, null, t.getEmail())))
				.isInstanceOf(DataIntegrityViolationException.class);
		// (tenant, gateway) is unique.
		assertThatThrownBy(() -> tenantGateways.saveAndFlush(
				com.kodicia.billing.gateways.domain.TenantGateway.create(t.getId(), m.gateway(), "x")))
				.isInstanceOf(DataIntegrityViolationException.class);
		// One transaction per checkout session.
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		CheckoutSession s = sessions.saveAndFlush(CheckoutSession.create(t.getId(), m.key().getId(), m.tenantGateway().getId(), "o",
				new BigDecimal("5.00"), null, null, "hash-" + UUID.randomUUID(), now.plusSeconds(60), now));
		transactions.saveAndFlush(Transaction.create(t.getId(), m.tenantGateway().getId(), s.getId(), "o",
				new BigDecimal("5.00"), null, null, now));
		assertThatThrownBy(() -> transactions.saveAndFlush(Transaction.create(t.getId(), m.tenantGateway().getId(),
				s.getId(), "o", new BigDecimal("5.00"), null, null, now)))
				.isInstanceOf(DataIntegrityViolationException.class);
		// Raw SQL: the unique violation surfaces as a duplicate key (SQLSTATE 23505) through Spring's translation.
		jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
				+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, ?, 'k', ?, ?, 'x', now(), now())",
				t.getId(), m.key().getId(), "0".repeat(64), s.getId());
		assertThatThrownBy(() -> jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, "
				+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, ?, 'k', ?, ?, 'x', now(), now())",
				t.getId(), m.key().getId(), "1".repeat(64), s.getId())).isInstanceOf(DuplicateKeyException.class);
	}

	@Test
	void checkConstraintsRejectBadAmountsAndStatuses() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		assertThatThrownBy(() -> sessions.saveAndFlush(CheckoutSession.create(m.id(), m.key().getId(), m.tenantGateway().getId(), "o",
				new BigDecimal("0.00"), null, null, "hash-" + UUID.randomUUID(), now.plusSeconds(60), now)))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, "
				+ "external_id, amount, token_hash, status, expires_at, created_at, updated_at) values "
				+ "(gen_random_uuid(), ?, ?, 'o', 5.00, ?, 'BOGUS', now(), now(), now())", m.id(),
				m.tenantGateway().getId(), "h-" + UUID.randomUUID()))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(TransactionStatus.values()).hasSize(8);
	}

	@Test
	void deletingAnApiKeyCascadesToScopesAndAllowedIpsButATenantWithChildrenCannotBeDeleted() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
		ApiKey key = keys.findAll().stream().filter(k -> k.getTenantId().equals(m.id())).findFirst().orElseThrow();
		key.update("key", Set.of(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ), null,
				Set.of("10.0.0.0/8", "2001:db8::/32"));
		keys.saveAndFlush(key);
		assertThat(count("select count(*) from api_key_scopes where api_key_id = ?", key.getId())).isEqualTo(2);
		assertThat(count("select count(*) from api_key_allowed_ips where api_key_id = ?", key.getId())).isEqualTo(2);

		// The tenant row still has dependants without ON DELETE CASCADE: PostgreSQL refuses (SQLSTATE 23503).
		assertThatThrownBy(() -> jdbc.update("delete from tenants where id = ?", m.id()))
				.isInstanceOf(DataIntegrityViolationException.class);

		jdbc.update("delete from api_keys where id = ?", key.getId());
		assertThat(count("select count(*) from api_key_scopes where api_key_id = ?", key.getId())).isZero();
		assertThat(count("select count(*) from api_key_allowed_ips where api_key_id = ?", key.getId())).isZero();
	}

	@Test
	void v15PublicKeyColumnIsUniqueNullableAndSessionsReferenceTheirApiKey() {
		assertThat(jdbc.queryForList("select table_name || '.' || column_name || ':' || is_nullable || ':' || data_type "
				+ "|| ':' || coalesce(character_maximum_length::text, '') from information_schema.columns where "
				+ "table_schema = 'public' and ((table_name = 'api_keys' and column_name = 'public_key') or "
				+ "(table_name = 'checkout_sessions' and column_name = 'api_key_id')) order by 1", String.class))
				.containsExactly("api_keys.public_key:YES:character varying:64",
						"checkout_sessions.api_key_id:YES:bigint:");

		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		ApiKey key = keys.findAll().stream().filter(k -> k.getTenantId().equals(m.id())).findFirst().orElseThrow();
		assertThat(key.getPublicKey()).as("merchant helper creates keys with a public key").isNotNull();

		// UNIQUE: a second key cannot take the same public key; any number of NULLs coexist.
		Merchant other = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		ApiKey otherKey = keys.findAll().stream().filter(k -> k.getTenantId().equals(other.id())).findFirst().orElseThrow();
		assertThatThrownBy(() -> jdbc.update("update api_keys set public_key = ? where id = ?", key.getPublicKey(),
				otherKey.getId())).isInstanceOf(DuplicateKeyException.class);
		jdbc.update("update api_keys set public_key = null where id in (?, ?)", key.getId(), otherKey.getId());
		assertThat(count("select count(*) from api_keys where public_key is null and id in (?, ?)", key.getId(),
				otherKey.getId())).isEqualTo(2);

		// FK: a session can reference an existing key, NULL, but not a missing key; a referenced key cannot be deleted.
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		CheckoutSession bound = sessions.saveAndFlush(CheckoutSession.create(m.id(), key.getId(),
				m.tenantGateway().getId(), "o", new BigDecimal("5.00"), null, null, "hash-" + UUID.randomUUID(),
				now.plusSeconds(60), now));
		CheckoutSession legacyShape = CheckoutSession.create(m.id(), -1L, m.tenantGateway().getId(), "o",
				new BigDecimal("5.00"), null, null, "hash-" + UUID.randomUUID(), now.plusSeconds(60), now);
		// The factory no longer allows a missing key: null the field to simulate a pre-V15 row.
		org.springframework.test.util.ReflectionTestUtils.setField(legacyShape, "apiKeyId", null);
		CheckoutSession legacy = sessions.saveAndFlush(legacyShape);
		assertThat(sessions.findById(bound.getId()).orElseThrow().getApiKeyId()).isEqualTo(key.getId());
		assertThat(sessions.findById(legacy.getId()).orElseThrow().getApiKeyId()).isNull();
		assertThatThrownBy(() -> sessions.saveAndFlush(CheckoutSession.create(m.id(), -42L, m.tenantGateway().getId(),
				"o", new BigDecimal("5.00"), null, null, "hash-" + UUID.randomUUID(), now.plusSeconds(60), now)))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("delete from api_keys where id = ?", key.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'checkout_sessions'",
				String.class)).contains("idx_checkout_sessions_api_key_id");
	}

	@Test
	void deletingTenantSettingsCascadesToAllowedOrigins() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		TenantSettings s = TenantSettings.create(m.id());
		s.replace("https://hooks.example.com/x", null, List.of("https://shop.example.com", "https://b.example.com:8443"));
		s = settings.saveAndFlush(s);
		assertThat(count("select count(*) from tenant_settings_allowed_origins where tenant_settings_id = ?", s.getId()))
				.isEqualTo(2);
		jdbc.update("delete from tenant_settings where id = ?", s.getId());
		assertThat(count("select count(*) from tenant_settings_allowed_origins where tenant_settings_id = ?", s.getId()))
				.isZero();
	}

	@Test
	void timestampsKeepMicrosecondsAndZoneOnTimestamptz() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		Instant t = Instant.parse("2026-02-10T15:00:00.123456Z");
		CheckoutSession s = sessions.saveAndFlush(CheckoutSession.create(m.id(), m.key().getId(), m.tenantGateway().getId(), "o",
				new BigDecimal("5.00"), null, new HashMap<>(), "hash-" + UUID.randomUUID(), t.plusSeconds(60), t));
		assertThat(sessions.findById(s.getId()).orElseThrow().getCreatedAt()).isEqualTo(t);
		Timestamp raw = jdbc.queryForObject("select created_at from checkout_sessions where id = ?", Timestamp.class,
				s.getId());
		assertThat(raw.toInstant()).isEqualTo(t);
	}

	@Test
	void v16AddsTheLinkColumnsTheUniqueClientRefAndTheJobDeadline() {
		List<String> columns = jdbc.queryForList("select column_name from information_schema.columns "
				+ "where table_name = 'transactions' and column_name in "
				+ "('gateway_client_ref', 'payment_url', 'payment_expires_at', 'last_checked_at')", String.class);
		assertThat(columns).containsExactlyInAnyOrder("gateway_client_ref", "payment_url", "payment_expires_at",
				"last_checked_at");
		assertThat(jdbc.queryForObject("select character_maximum_length from information_schema.columns "
				+ "where table_name = 'transactions' and column_name = 'gateway_client_ref'", Integer.class))
				.isEqualTo(15);
		assertThat(jdbc.queryForObject("select character_maximum_length from information_schema.columns "
				+ "where table_name = 'transactions' and column_name = 'payment_url'", Integer.class)).isEqualTo(500);
		assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'transactions'", String.class))
				.contains("uq_transactions_gateway_client_ref");
		assertThat(jdbc.queryForObject("select count(*) from information_schema.columns "
				+ "where table_name = 'outbox_jobs' and column_name = 'deadline_at'", Long.class)).isEqualTo(1L);
	}
}
