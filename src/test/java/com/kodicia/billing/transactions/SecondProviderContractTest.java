package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.Transaction;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/**
 * Contract of "a new provider is a drop-in": a test-only second LINK provider (ACMEPAY, see {@link AcmePayProvider}) is
 * registered next to the real Payphone adapter through a test configuration and goes through the SHARED code only:
 * credentials validation, short client reference, the pay action, the VERIFY job and the on-demand result check. No
 * file under {@code src/main} is edited for it.
 */
@Import({ FakeLinkAdapter.Adapters.class, AcmePayProvider.Config.class })
public class SecondProviderContractTest extends TransactionsTestSupport {

	static final String PAY = "/api/v1/checkout/session/pay";
	static final String RESULT = "/api/v1/checkout/session/result";

	@Autowired
	AcmePayProvider.Adapter acme;
	@Autowired
	CreateTenantGateway createTenantGateway;
	@Autowired
	ReplaceTenantGatewayCredentials replaceCredentials;
	@Autowired
	PaymentGatewayRegistry registry;
	@Autowired
	OutboxWorker worker;
	@jakarta.persistence.PersistenceContext
	jakarta.persistence.EntityManager entityManager;

	@BeforeEach
	void reset() {
		acme.reset();
	}

	private Gateway catalog(String code) {
		return gateways.findAll().stream().filter(g -> g.getCode().equals(code)).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create(code, code, null)));
	}

	private Merchant acmeMerchant() {
		Merchant base = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Gateway gateway = catalog(AcmePayProvider.CODE);
		TenantGateway tg = tenantGateways.saveAndFlush(
				TenantGateway.create(base.tenant().getId(), gateway, cipher.encrypt("{\"apiKey\":\"acme-secret\"}")));
		return new Merchant(base.tenant(), base.apiKey(), gateway, tg, base.key());
	}

	private String clientRefOf(Transaction t) {
		entityManager.flush();
		return jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class,
				t.getId());
	}

	// ---- registration ----

	@Test
	void bothProvidersAreRegisteredSideBySide() {
		assertThat(registry.find("PAYPHONE")).isPresent();
		assertThat(registry.find(AcmePayProvider.CODE)).containsSame(acme);
	}

	// ---- credentials ----

	@Test
	void enablingAcmePayValidatesItsOwnCredentialsAndPayphonesRuleDoesNotApply() {
		var tenant = merchant(ApiKeyScope.TRANSACTIONS_READ).tenant();
		Gateway acmeGateway = catalog(AcmePayProvider.CODE);

		assertThatThrownBy(() -> createTenantGateway.execute(tenant.getPublicId(), acmeGateway.getPublicId(),
				Map.of("token", "t", "storeId", "s"))).isInstanceOf(InvalidGatewayCredentialsException.class)
						.hasMessageContaining("ACMEPAY").hasMessageContaining("apiKey")
						.hasMessageNotContaining("storeId");
		assertThatThrownBy(() -> createTenantGateway.execute(tenant.getPublicId(), acmeGateway.getPublicId(),
				Map.of("apiKey", " "))).isInstanceOf(InvalidGatewayCredentialsException.class);
		TenantGateway enabled = createTenantGateway.execute(tenant.getPublicId(), acmeGateway.getPublicId(),
				Map.of("apiKey", "acme-secret"));
		assertThat(enabled.isEnabled()).isTrue();
	}

	@Test
	void anAcmePayShapedBodyIsRejectedForPayphoneAndViceVersa() {
		var tenant = merchant(ApiKeyScope.TRANSACTIONS_READ).tenant();
		Gateway payphone = catalog("PAYPHONE");

		assertThatThrownBy(() -> createTenantGateway.execute(tenant.getPublicId(), payphone.getPublicId(),
				Map.of("apiKey", "acme-secret"))).isInstanceOf(InvalidGatewayCredentialsException.class)
						.hasMessageContaining("storeId");
		TenantGateway enabled = createTenantGateway.execute(tenant.getPublicId(), payphone.getPublicId(),
				Map.of("token", "t", "storeId", "s"));
		// Re-keying is validated by the same per-gateway rule.
		assertThatThrownBy(() -> replaceCredentials.execute(tenant.getPublicId(), enabled.getPublicId(),
				Map.of("apiKey", "x"))).isInstanceOf(InvalidGatewayCredentialsException.class);
		assertThatCode(() -> replaceCredentials.execute(tenant.getPublicId(), enabled.getPublicId(),
				Map.of("token", "t2", "storeId", "s2"))).doesNotThrowAnyException();
	}

	// ---- pay / verify ----

	@Test
	void payReturnsTheOpenUrlActionAndTheReferenceHasTheAcmePayLength() throws Exception {
		Merchant m = acmeMerchant();
		Seeded s = seedOpenSession(m, "10.05");

		mvc.perform(post(PAY).headers(widgetHeaders(s.token()))).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.action.type").value("OPEN_URL"))
				.andExpect(jsonPath("$.action.url").value(org.hamcrest.Matchers.startsWith("https://pay.acmepay.test/l/")));

		Transaction t = onlyTransaction(m);
		String ref = clientRefOf(t);
		assertThat(ref).hasSize(AcmePayProvider.REFERENCE_LENGTH).matches("[A-Z2-7]{12}");
		assertThat(acme.initiations).hasSize(1);
		assertThat(acme.initiations.get(0).clientRef()).isEqualTo(ref);
		assertThat(jobCount("VERIFY", t.getId())).isEqualTo(1);
		assertThat(jobCount("CHARGE", t.getId())).isZero();
	}

	@Test
	void theVerifyJobSettlesAcmePayThroughTheSharedCodeAndQueuesTheWebhookOnce() throws Exception {
		Merchant m = acmeMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		mvc.perform(post(PAY).headers(widgetHeaders(s.token()))).andExpect(status().isOk());
		Transaction t = onlyTransaction(m);
		String ref = clientRefOf(t);
		acme.lookup = q -> java.util.Optional.of(ChargeResult.approved("acme-777"));

		entityManager.flush();
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), t.getId());
		worker.runOnce();
		entityManager.flush();
		entityManager.clear();

		assertThat(acme.queries).hasSize(1);
		assertThat(acme.queries.get(0).idempotencyKey()).isEqualTo(ref);
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(jdbc.queryForObject("select gateway_reference from transactions where id = ?", String.class,
				t.getId())).isEqualTo("acme-777");
		assertThat(jobCount("WEBHOOK", t.getId())).isEqualTo(1);
		assertThat(jobStatus("VERIFY", t.getId())).isEqualTo("DONE");
	}

	// ---- result endpoint: the interval is the provider's ----

	@Test
	void theResultEndpointThrottlesWithAcmePaysIntervalNotPayphones() throws Exception {
		Merchant m = acmeMerchant();
		Seeded s = seedOpenSession(m, "10.05");
		mvc.perform(post(PAY).headers(widgetHeaders(s.token()))).andExpect(status().isOk());

		mvc.perform(get(RESULT).headers(widgetHeaders(s.token()))).andExpect(status().isOk())
				.andExpect(jsonPath("$.paymentStatus").value("AWAITING_PAYMENT"))
				.andExpect(jsonPath("$.action.type").value("OPEN_URL"));
		assertThat(acme.queries).as("first poll checks").hasSize(1);

		// 4 s ago is outside Payphone's 3 s interval but inside ACMEPAY's 30 s one: no new check.
		entityManager.flush();
		jdbc.update("update transactions set last_checked_at = ?", Timestamp.from(Instant.now().minusSeconds(4)));
		entityManager.clear();
		mvc.perform(get(RESULT).headers(widgetHeaders(s.token()))).andExpect(status().isOk());
		assertThat(acme.queries).as("inside ACMEPAY's interval").hasSize(1);

		entityManager.flush();
		jdbc.update("update transactions set last_checked_at = ?", Timestamp.from(Instant.now().minusSeconds(31)));
		entityManager.clear();
		mvc.perform(get(RESULT).headers(widgetHeaders(s.token()))).andExpect(status().isOk());
		assertThat(acme.queries).as("after ACMEPAY's interval").hasSize(2);
	}

	private Transaction onlyTransaction(Merchant m) {
		entityManager.flush();
		entityManager.clear();
		return transactions.findAll().stream().filter(t -> t.getTenantId().equals(m.tenant().getId())).findFirst()
				.orElseThrow();
	}

	private long jobCount(String type, Long aggregateId) {
		return jdbc.queryForObject("select count(*) from outbox_jobs where type = ? and aggregate_id = ?", Long.class,
				type, aggregateId);
	}

	private String jobStatus(String type, Long aggregateId) {
		return jdbc.queryForObject("select status from outbox_jobs where type = ? and aggregate_id = ?", String.class,
				type, aggregateId);
	}

	private String statusOf(Transaction t) {
		return jdbc.queryForObject("select status from transactions where id = ?", String.class, t.getId());
	}
}
