package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.ops.AuditResult;
import com.kodicia.billing.ops.OpsConflictException;
import com.kodicia.billing.ops.WebhookRedeliveryService;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.webhook.WebhookEnqueuer;
import com.kodicia.billing.transactions.webhook.WebhookRequest;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import com.kodicia.billing.transactions.webhook.WebhookSigner;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Webhook redelivery with REAL commits: the same event is sent again with a new signature and the {@code Kodicia-Redelivery}
 * header, the delivery log keeps counting, merchant redeliveries are not staff-audited and an admin redelivery commits or rolls
 * back together with its audit row.
 */
@Import(AdminTokens.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class WebhookRedeliveryCommittedTest extends TransactionsTestSupport {

	static final String SECRET = "whsec_redelivery_committed_secret";
	static final String URL = "https://hooks.example.com/in/redelivery-private-token";
	static final String HEADER = "Kodicia-Redelivery";

	@Autowired
	AdminTokens admin;
	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	WebhookEnqueuer enqueuer;
	@Autowired
	WebhookRedeliveryService redelivery;
	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	PlatformTransactionManager transactionManager;

	private Merchant merchant;
	private Transaction transaction;

	@BeforeEach
	void setUp() {
		resolver.reset();
		sender.reset();
		merchant = merchant(ApiKeyScope.TRANSACTIONS_READ, ApiKeyScope.WEBHOOKS_WRITE);
		webhookSettings(merchant, URL, SECRET);
		transaction = seedTransaction(merchant, "redeliver-1", "5.00", TransactionStatus.APPROVED, Instant.now());
		enqueuer.enqueueFor(transaction);
	}

	@AfterEach
	void cleanUp() {
		Long tenantId = merchant.tenant().getId();
		List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?", Long.class,
				tenantId);
		jdbc.update("delete from admin_audit_log");
		jdbc.update("delete from outbox_jobs");
		jdbc.update("delete from transactions where tenant_id = ?", tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_settings where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	private OutboxJob job() {
		return jobs.findByTypeAndAggregateId("WEBHOOK", transaction.getId()).orElseThrow();
	}

	private long auditRows() {
		return jdbc.queryForObject("select count(*) from admin_audit_log", Long.class);
	}

	private List<Map<String, Object>> deliveries() {
		return jdbc.queryForList("select attempt_no, outcome, http_status from webhook_deliveries where transaction_id = ? "
				+ "order by attempt_no", transaction.getId());
	}

	private void merchantRedeliver() throws Exception {
		mvc.perform(post(TRANSACTIONS + "/" + transaction.getPublicId() + "/webhooks/redeliver").header(KEY_HEADER,
				merchant.apiKey())).andExpect(status().isAccepted());
	}

	private void deliverFirstTime() {
		assertThat(worker.runOnce()).isEqualTo(1);
		assertThat(job().getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void theFirstDeliveryHasNoRedeliveryHeader() {
		deliverFirstTime();

		assertThat(sender.requests).hasSize(1);
		assertThat(sender.requests.get(0).headers()).doesNotContainKey(HEADER);
		assertThat(deliveries()).hasSize(1);
	}

	@Test
	void aMerchantRedeliverySendsTheSameEventAgainWithAFreshSignatureAndTheHeaderAndIsLoggedButNotAudited() throws Exception {
		deliverFirstTime();
		String eventId = (String) job().getPayload().get("eventId");

		merchantRedeliver();
		assertThat(job().getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(sender.requests).hasSize(2);
		WebhookRequest first = sender.requests.get(0);
		WebhookRequest second = sender.requests.get(1);
		assertThat(second.headers().get("Kodicia-Event-Id")).isEqualTo(eventId).isEqualTo(first.headers().get("Kodicia-Event-Id"));
		assertThat(second.headers()).containsEntry(HEADER, "true");
		assertThat(first.headers()).doesNotContainKey(HEADER);
		assertThat(WebhookSigner.verify(SECRET, second.headers().get("Kodicia-Signature"), second.body())).isTrue();
		assertThat(second.headers().get("Kodicia-Signature")).startsWith("t=");
		assertThat(second.body()).as("the body is rebuilt from the same event").isEqualTo(first.body());
		assertThat(job().getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(deliveries()).hasSize(2);
		assertThat(deliveries()).extracting(r -> ((Number) r.get("attempt_no")).intValue()).containsExactly(1, 2);
		assertThat(auditRows()).as("a merchant redelivery is in the delivery log, not in the staff audit").isZero();
	}

	@Test
	void anAdminRedeliveryAlsoCarriesTheHeaderAndLeavesOneAuditRow() throws Exception {
		deliverFirstTime();

		mvc.perform(post("/api/v1/admin/transactions/" + transaction.getPublicId() + "/webhooks/redeliver").header(
				"Authorization", admin.bearer())).andExpect(status().isAccepted());
		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(sender.requests.get(1).headers()).containsEntry(HEADER, "true");
		assertThat(jdbc.queryForList("select action, result_code from admin_audit_log")).hasSize(1).first().satisfies(
				row -> assertThat(row).containsEntry("action", "WEBHOOK_REDELIVER").containsEntry("result_code", "OK"));
	}

	@Test
	void anAutomaticRetryAfterAFailedAttemptAlsoCarriesTheHeaderBecauseTheLogShowsAPreviousAttempt() {
		sender.behaviour = r -> WebhookSendResult.response(503);
		assertThat(worker.runOnce()).isEqualTo(1);
		sender.behaviour = r -> WebhookSendResult.response(200);
		jdbc.update("update outbox_jobs set next_attempt_at = ? where id = ?", Timestamp.from(Instant.now().minusSeconds(1)),
				job().getId());

		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(sender.requests).hasSize(2);
		assertThat(sender.requests.get(0).headers()).doesNotContainKey(HEADER);
		assertThat(sender.requests.get(1).headers()).containsEntry(HEADER, "true");
		assertThat(job().getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void aRedeliveryOfADeadWebhookThatKeepsFailingEndsDeadAgainAndTheLogShowsEveryAttempt() throws Exception {
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("169.254.169.254"));
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1 where id = ?", job().getId());
		worker.runOnce();
		assertThat(job().getStatus()).isEqualTo(OutboxStatus.DEAD);

		merchantRedeliver();
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1 where id = ?", job().getId());
		worker.runOnce();

		assertThat(job().getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(deliveries()).extracting(r -> r.get("outcome")).containsExactly("BLOCKED_ADDRESS", "BLOCKED_ADDRESS");
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void noUrlSecretSignatureOrBodyReachesAResponseATableOrALogLine() throws Exception {
		ListAppender<ILoggingEvent> logs = new ListAppender<>();
		logs.start();
		Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		root.addAppender(logs);
		try {
			deliverFirstTime();
			StringBuilder seen = new StringBuilder();
			String merchantBody = mvc.perform(post(TRANSACTIONS + "/" + transaction.getPublicId() + "/webhooks/redeliver")
					.header(KEY_HEADER, merchant.apiKey())).andExpect(status().isAccepted()).andReturn().getResponse()
					.getContentAsString();
			seen.append(merchantBody);
			assertThat(worker.runOnce()).isEqualTo(1);
			seen.append(mvc.perform(get(TRANSACTIONS + "/" + transaction.getPublicId() + "/webhooks").header(KEY_HEADER,
					merchant.apiKey())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			seen.append(mvc.perform(get("/api/v1/admin/transactions/" + transaction.getPublicId() + "/webhooks").header(
					"Authorization", admin.bearer())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
			seen.append(mvc.perform(post("/api/v1/admin/transactions/" + transaction.getPublicId() + "/webhooks/redeliver")
					.header("Authorization", admin.bearer())).andExpect(status().isAccepted()).andReturn().getResponse()
					.getContentAsString());
			assertThat(worker.runOnce()).isEqualTo(1);
			seen.append(jdbc.queryForList("select * from webhook_deliveries"));
			seen.append(jdbc.queryForList("select * from admin_audit_log"));
			seen.append(jdbc.queryForList("select * from outbox_jobs"));
			logs.list.forEach(e -> seen.append(e.getFormattedMessage()).append(e.getThrowableProxy() == null ? "" : "!"));

			String signature = sender.requests.get(1).headers().get("Kodicia-Signature");
			String everything = seen.toString();
			assertThat(everything).doesNotContain(URL).doesNotContain("hooks.example.com").doesNotContain("redelivery-private-token")
					.doesNotContain(SECRET).doesNotContain(signature).doesNotContain("v1=")
					.doesNotContain("redeliver-1").doesNotContain("\"amount\"").doesNotContain(merchant.apiKey());
		}
		finally {
			root.detachAppender(logs);
		}
	}

	// ---------------- atomicity of the audited admin action ----------------

	private void makeDone() {
		jdbc.update("update outbox_jobs set status = 'DONE', attempts = 1 where id = ?", job().getId());
	}

	private Object payloadOf(OutboxJob job) {
		return job.getPayload().get("redeliveries");
	}

	@Test
	void rollingBackAnAdminRedeliveryLeavesNeitherTheResetNorTheAuditRow() {
		makeDone();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			WebhookRedeliveryService.Redelivery result = redelivery.redeliverByStaff(admin.seeded().getPublicId(),
					transaction.getPublicId());
			assertThat(result.result()).isEqualTo(AuditResult.OK);
			assertThat(jdbc.queryForObject("select status from outbox_jobs where id = ?", String.class, job().getId()))
					.as("the effect is visible inside the open transaction").isEqualTo("PENDING");
			assertThat(auditRows()).as("and so is its audit row (same transaction)").isEqualTo(1);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(job().getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(payloadOf(job())).isNull();
		assertThat(auditRows()).isZero();
	}

	@Test
	void ifTheAuditRowCannotBeWrittenTheRedeliveryIsRolledBackToo() {
		makeDone();
		jdbc.execute("alter table admin_audit_log add constraint ck_test_block_audit check (1 = 0)");
		try {
			assertThatThrownBy(() -> redelivery.redeliverByStaff(admin.seeded().getPublicId(), transaction.getPublicId()))
					.isInstanceOf(RuntimeException.class);
		}
		finally {
			jdbc.execute("alter table admin_audit_log drop constraint ck_test_block_audit");
		}
		assertThat(job().getStatus()).as("no audit row, so no effect").isEqualTo(OutboxStatus.DONE);
		assertThat(payloadOf(job())).isNull();
	}

	@Test
	void aRefusedAdminRedeliveryIsRecordedAndStaysCommitted() throws Exception {
		mvc.perform(post("/api/v1/admin/transactions/" + transaction.getPublicId() + "/webhooks/redeliver").header(
				"Authorization", admin.bearer())).andExpect(status().isConflict());

		assertThat(job().getStatus()).as("still PENDING: the first delivery was never made").isEqualTo(OutboxStatus.PENDING);
		assertThat(jdbc.queryForList("select action, result_code from admin_audit_log")).hasSize(1).first().satisfies(
				row -> assertThat(row).containsEntry("action", "WEBHOOK_REDELIVER").containsEntry("result_code",
						"JOB_IN_FLIGHT"));
	}

	@Test
	void aWorkerClaimingTheJobMeanwhileIsAConflictWithNoEffectAndNoAuditRow() {
		makeDone();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		TransactionTemplate other = new TransactionTemplate(transactionManager);
		other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			jobs.findByTypeAndAggregateId("WEBHOOK", transaction.getId()).orElseThrow();
			other.executeWithoutResult(t -> jdbc.update(
					"update outbox_jobs set status = 'PROCESSING', version = version + 1 where id = ?", job().getId()));
			redelivery.redeliverByStaff(admin.seeded().getPublicId(), transaction.getPublicId());
		})).isInstanceOf(OpsConflictException.class)
				.hasMessage("The job changed while the request was processed. Reload and try again.");

		assertThat(job().getStatus()).isEqualTo(OutboxStatus.PROCESSING);
		assertThat(auditRows()).isZero();
	}

	@Test
	void anUnknownTransactionLeavesNothing() {
		assertThatThrownBy(() -> redelivery.redeliverByStaff(admin.seeded().getPublicId(), UUID.randomUUID()))
				.isInstanceOf(RuntimeException.class);
		assertThat(auditRows()).isZero();
	}
}
