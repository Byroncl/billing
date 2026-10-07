package com.kodicia.billing.postgres;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.repository.TenantLimitsRepository;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Base of the PostgreSQL-only tests: the full application against the shared container, NOT transactional (these
 * tests need real commits and several connections), and every tenant a test creates is removed afterwards so the
 * committed data never leaks into the other tests that share the container.
 */
@SpringBootTest
@AutoConfigureMockMvc
@PostgresTest
abstract class PgIntegrationTest {

	static final String KEY_HEADER = "X-API-Key";
	static final String SESSIONS = "/api/v1/merchant/checkout-sessions";

	@Autowired
	MockMvc mvc;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	TenantRepository tenants;
	@Autowired
	ApiKeyRepository keys;
	@Autowired
	GatewayRepository gateways;
	@Autowired
	TenantGatewayRepository tenantGateways;
	@Autowired
	TenantLimitsRepository limits;
	@Autowired
	CredentialsCipher cipher;

	/** A committed tenant with an API key, one catalog gateway enabled for it, and the secret of the key. */
	record Merchant(Tenant tenant, String apiKey, Gateway gateway, TenantGateway tenantGateway, ApiKey key) {

		String publicKey() {
			return key.getPublicKey();
		}

		Long id() {
			return tenant.getId();
		}

		String code() {
			return gateway.getCode();
		}
	}

	private final List<Merchant> created = new ArrayList<>();

	Merchant merchant(ApiKeyScope... scopes) {
		Tenant tenant = tenants.saveAndFlush(
				Tenant.create("Acme", "pg-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey key = keys.saveAndFlush(ApiKey.create(tenant.getId(), "key", Set.of(scopes), null, g.prefix(), g.hash(),
				Set.of(), new ApiKeySecrets().generatePublicKey()));
		Gateway gateway = gateways.saveAndFlush(
				Gateway.create("GW" + UUID.randomUUID().toString().substring(0, 12), "Gateway name", null));
		TenantGateway tg = tenantGateways.saveAndFlush(
				TenantGateway.create(tenant.getId(), gateway, cipher.encrypt("{\"apiKey\":\"gw-secret\"}")));
		Merchant m = new Merchant(tenant, g.secret(), gateway, tg, key);
		created.add(m);
		return m;
	}

	void setLimits(Merchant m, String max, Integer count, String monthly) {
		TenantLimits l = TenantLimits.create(m.id());
		l.replace(max == null ? null : new BigDecimal(max), count, monthly == null ? null : new BigDecimal(monthly));
		limits.saveAndFlush(l);
	}

	long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	@AfterEach
	void removeCreatedTenants() {
		jdbc.update("delete from outbox_jobs");
		for (Merchant m : created) {
			Long id = m.id();
			jdbc.update("delete from idempotency_keys where tenant_id = ?", id);
			jdbc.update("delete from transactions where tenant_id = ?", id);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", id);
			jdbc.update("delete from tenant_limits where tenant_id = ?", id);
			jdbc.update("delete from tenant_settings where tenant_id = ?", id);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", id);
			jdbc.update("delete from api_keys where tenant_id = ?", id);
			jdbc.update("delete from tenants where id = ?", id);
			jdbc.update("delete from gateways where id = ?", m.gateway().getId());
		}
		created.clear();
	}
}
