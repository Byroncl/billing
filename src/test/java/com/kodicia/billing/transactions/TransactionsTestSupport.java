package com.kodicia.billing.transactions;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantLimitsRepository;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Seeds tenants, keys, gateways, limits, sessions and transactions over the real stack (rolled back per test). */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ FakeGatewayAdapter.Adapters.class, FakeWebhookInfra.Fakes.class })
@Transactional
public abstract class TransactionsTestSupport {

	static final String KEY_HEADER = "X-API-Key";
	static final String TOKEN_HEADER = "X-Checkout-Token";
	static final String PUBLIC_KEY_HEADER = "X-Public-Key";
	/** Public key of the API key that created each seeded session, by raw token (widget calls need both headers). */
	private static final Map<String, String> PUBLIC_KEY_BY_TOKEN = new java.util.concurrent.ConcurrentHashMap<>();
	/** A well-formed public key no API key owns. */
	static final String UNKNOWN_PUBLIC_KEY = "kod_pk_UNKNOWNUNKNOWNUNKNOWN00";
	static final String SESSIONS = "/api/v1/merchant/checkout-sessions";
	static final String TRANSACTIONS = "/api/v1/merchant/transactions";

	@Autowired
	MockMvc mvc;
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
	CheckoutSessionRepository sessions;
	@Autowired
	TransactionRepository transactions;
	@Autowired
	CredentialsCipher cipher;
	@Autowired
	JdbcTemplate jdbc;

	/** A tenant with an API key, an active catalog gateway enabled for it, and the secret of the key. */
	record Merchant(Tenant tenant, String apiKey, Gateway gateway, TenantGateway tenantGateway, ApiKey key) {

		String publicKey() {
			return key.getPublicKey();
		}

		String code() {
			return gateway.getCode();
		}
	}

	Merchant merchant(ApiKeyScope... scopes) {
		Tenant tenant = tenants.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey key = keys.saveAndFlush(ApiKey.create(tenant.getId(), "key", Set.of(scopes), null, g.prefix(), g.hash(),
				Set.of(), new ApiKeySecrets().generatePublicKey()));
		Gateway gateway = newGateway();
		TenantGateway tg = enable(tenant, gateway);
		return new Merchant(tenant, g.secret(), gateway, tg, key);
	}

	/** A second API key of the SAME tenant (same gateway), with its own secret and public key. */
	Merchant siblingKey(Merchant m, ApiKeyScope... scopes) {
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey key = keys.saveAndFlush(ApiKey.create(m.tenant().getId(), "key-2", Set.of(scopes), null, g.prefix(),
				g.hash(), Set.of(), new ApiKeySecrets().generatePublicKey()));
		return new Merchant(m.tenant(), g.secret(), m.gateway(), m.tenantGateway(), key);
	}

	/** A merchant whose enabled gateway has the code the {@link FakeGatewayAdapter} is registered under. */
	Merchant merchantWithAdapter() {
		Merchant base = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Gateway fake = gateways.saveAndFlush(Gateway.create(FakeGatewayAdapter.CODE, "Fake", null));
		return new Merchant(base.tenant(), base.apiKey(), fake, enable(base.tenant(), fake), base.key());
	}

	Gateway newGateway() {
		return gateways.saveAndFlush(Gateway.create("GW" + UUID.randomUUID().toString().substring(0, 12),
				"Gateway name", null));
	}

	TenantGateway enable(Tenant tenant, Gateway gateway) {
		return tenantGateways.saveAndFlush(
				TenantGateway.create(tenant.getId(), gateway, cipher.encrypt("{\"apiKey\":\"gw-secret\"}")));
	}

	@Autowired
	TenantSettingsRepository settingsRepository;

	/** Stores webhook settings for the merchant; a null url or secret leaves that part unconfigured. */
	TenantSettings webhookSettings(Merchant m, String url, String secret) {
		TenantSettings s = TenantSettings.create(m.tenant().getId());
		s.replace(url, null);
		if (secret != null) {
			s.rotateWebhookSecret(cipher.encrypt(secret));
		}
		return settingsRepository.saveAndFlush(s);
	}

	void setLimits(Merchant m, String max, Integer count, String monthly) {
		TenantLimits l = TenantLimits.create(m.tenant().getId());
		l.replace(max == null ? null : new BigDecimal(max), count, monthly == null ? null : new BigDecimal(monthly));
		limits.saveAndFlush(l);
	}

	/** Persists an OPEN session for the merchant's gateway and returns it with its raw token. */
	record Seeded(CheckoutSession session, String token) {
	}

	/** A session created by the merchant's key (so its widget calls must carry that key's public key). */
	Seeded seedSession(Merchant m, String amount, Instant expiresAt) {
		return seedSession(m.tenant(), m.key(), m.tenantGateway(), amount, expiresAt);
	}

	/** A session created by {@code key} (an API key of {@code tenant}). */
	Seeded seedSession(Tenant tenant, ApiKey key, TenantGateway tg, String amount, Instant expiresAt) {
		String token = "chk_" + UUID.randomUUID();
		CheckoutSession s = sessions.saveAndFlush(CheckoutSession.create(tenant.getId(), key.getId(), tg.getId(),
				"order-1", new BigDecimal(amount), "A description", Map.of("plan", "pro"), ApiKeySecrets.hash(token),
				expiresAt, Instant.now()));
		PUBLIC_KEY_BY_TOKEN.put(token, key.getPublicKey());
		return new Seeded(s, token);
	}

	/** Both widget headers for {@code token}: its creator's public key when seeded here, else an unknown one. */
	static org.springframework.http.HttpHeaders widgetHeaders(String token) {
		org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
		headers.set(TOKEN_HEADER, token);
		headers.set(PUBLIC_KEY_HEADER, PUBLIC_KEY_BY_TOKEN.getOrDefault(token, UNKNOWN_PUBLIC_KEY));
		return headers;
	}

	/** A session WITHOUT a creating API key (the pre-V15 shape): the widget rejects it. */
	Seeded seedSession(Tenant tenant, TenantGateway tg, String amount, Instant expiresAt) {
		String token = "chk_" + UUID.randomUUID();
		CheckoutSession legacy = CheckoutSession.create(tenant.getId(), -1L, tg.getId(), "order-1",
				new BigDecimal(amount), "A description", Map.of("plan", "pro"), ApiKeySecrets.hash(token), expiresAt,
				Instant.now());
		// The factory no longer allows a missing key: null the field to simulate a pre-V15 row.
		org.springframework.test.util.ReflectionTestUtils.setField(legacy, "apiKeyId", null);
		CheckoutSession s = sessions.saveAndFlush(legacy);
		return new Seeded(s, token);
	}

	Seeded seedOpenSession(Merchant m, String amount) {
		return seedSession(m, amount, Instant.now().plus(15, ChronoUnit.MINUTES));
	}

	Transaction seedTransaction(Merchant m, String externalId, String amount, TransactionStatus status,
			Instant createdAt) {
		return seedTransaction(m.tenant(), m.tenantGateway(), externalId, amount, status, createdAt);
	}

	Transaction seedTransaction(Tenant tenant, TenantGateway tg, String externalId, String amount,
			TransactionStatus status, Instant createdAt) {
		Seeded s = seedSession(tenant, tg, amount, createdAt.plus(15, ChronoUnit.MINUTES));
		Transaction t = Transaction.create(tenant.getId(), tg.getId(), s.session().getId(), externalId,
				new BigDecimal(amount), "desc", Map.of("k", "v"), createdAt);
		if (status != TransactionStatus.PENDING) {
			// Seeds the status through the domain method (the table is enforced); the event is not persisted here.
			t.transitionTo(EventType.forStatus(status), null, Source.SYSTEM, null,
					status.isFinal() ? "ref-" + status : null, Instant.now());
		}
		return transactions.saveAndFlush(t);
	}
}
