package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Webhooks end to end with REAL commits: atomic enqueue, delivery outside any DB transaction, retries, no leaks. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class WebhookCommittedFlowTest extends TransactionsTestSupport {

	static final String SECRET = "whsec_committed_flow_secret";
	static final String URL = "https://hooks.example.com/in/private-token-xyz";

	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	PaymentService payments;
	@Autowired
	PlatformTransactionManager transactionManager;

	private Merchant merchant;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() {
		adapter.reset();
		resolver.reset();
		sender.reset();
		merchant = merchantWithAdapter();
		webhookSettings(merchant, URL, SECRET);
		logs = new ListAppender<>();
		logs.start();
		((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
	}

	@AfterEach
	void cleanUp() {
		((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
		Long tenantId = merchant.tenant().getId();
		List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
				Long.class, tenantId);
		jdbc.update("delete from outbox_jobs");
		jdbc.update("delete from transactions where tenant_id = ?", tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_settings where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	private Transaction payAndReload() throws Exception {
		Seeded s = seedOpenSession(merchant, "15.00");
		mvc.perform(post("/api/v1/checkout/session/pay").headers(widgetHeaders(s.token()))).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PENDING"));
		return transactions.findAll().stream().filter(t -> t.getTenantId().equals(merchant.tenant().getId()))
				.findFirst().orElseThrow();
	}

	private OutboxJob job(String type, Transaction t) {
		return jobs.findByTypeAndAggregateId(type, t.getId()).orElseThrow();
	}

	private Transaction reload(Transaction t) {
		return transactions.findById(t.getId()).orElseThrow();
	}

	private void makeDueNow(OutboxJob job) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), job.getId());
	}

	private String allLogs() {
		return String.join("\n", logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
	}

	@Test
	void theChargeCommitsTheFinalStatusAndTheWebhookJobTogether() throws Exception {
		Transaction t = payAndReload();
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", t.getId())).as("PENDING emits nothing").isEmpty();

		worker.runOnce();

		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
		OutboxJob webhook = job("WEBHOOK", t);
		assertThat(webhook.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(webhook.getPayload()).containsEntry("type", "transaction.approved");
		assertThat(sender.requests).as("the charge run sends nothing").isEmpty();
	}

	@Test
	void rollingBackTheFinalStatusRollsBackTheWebhookJobToo() throws Exception {
		Transaction t = payAndReload();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
			payments.applyResult(t.getId(), ChargeResult.approved("gw-1"));
			assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'WEBHOOK'", Long.class))
					.as("the webhook job exists inside the open transaction").isEqualTo(1);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.PENDING);
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", t.getId())).isEmpty();
	}

	@Test
	void theWebhookIsDeliveredOutsideAnyDatabaseTransactionAndMarkedDone() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();

		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(sender.requests).hasSize(1);
		assertThat(sender.transactionActive).as("the HTTP port is never called inside a DB transaction")
				.containsExactly(false);
		assertThat(job("WEBHOOK", t).getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}

	@Test
	void aServerErrorRetriesWithBackoffKeepingTheSameEventAndThenSucceeds() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		sender.behaviour = r -> WebhookSendResult.response(503);

		worker.runOnce();

		OutboxJob retried = job("WEBHOOK", t);
		assertThat(retried.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(retried.getAttempts()).isEqualTo(1);
		assertThat(retried.getLastError()).isEqualTo("HTTP_503");
		assertThat(retried.getNextAttemptAt()).as("backoff: not due yet").isAfter(Instant.now());
		assertThat(worker.runOnce()).isZero();

		sender.behaviour = r -> WebhookSendResult.response(200);
		makeDueNow(retried);
		worker.runOnce();

		assertThat(sender.requests).hasSize(2);
		assertThat(sender.requests.get(1).headers().get("Kodicia-Event-Id"))
				.isEqualTo(sender.requests.get(0).headers().get("Kodicia-Event-Id"))
				.isEqualTo(job("WEBHOOK", t).getPayload().get("eventId"));
		assertThat(job("WEBHOOK", t).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void blockedAddressRetriesThenEndsDeadWithoutTouchingTheTransaction() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("169.254.169.254"));
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1 where type = 'WEBHOOK'");

		worker.runOnce();

		OutboxJob dead = job("WEBHOOK", t);
		assertThat(dead.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(dead.getLastError()).isEqualTo("BLOCKED_ADDRESS");
		assertThat(sender.requests).isEmpty();
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}

	@Test
	void exhaustedWebhookAttemptsEndDeadAndNeverTouchTheTransaction() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		sender.behaviour = r -> WebhookSendResult.timeout();
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1 where type = 'WEBHOOK'");
		Long version = reload(t).getVersion();

		worker.runOnce();

		OutboxJob dead = job("WEBHOOK", t);
		assertThat(dead.getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(dead.getLastError()).isEqualTo("TIMEOUT");
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(reload(t).getVersion()).isEqualTo(version);
	}

	@Test
	void anExhaustedChargeFailsTheTransactionAndQueuesTransactionFailedInTheSameCommit() throws Exception {
		Transaction t = payAndReload();
		adapter.behaviour = r -> {
			throw new IllegalStateException("down");
		};
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1 where type = 'CHARGE'");

		worker.runOnce();

		assertThat(job("CHARGE", t).getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.FAILED);
		assertThat(job("WEBHOOK", t).getPayload()).containsEntry("type", "transaction.failed");

		worker.runOnce();
		assertThat(sender.requests).hasSize(1);
	}

	@Test
	void withoutASecretTheJobEndsSkippedAndNothingIsSent() throws Exception {
		jdbc.update("update tenant_settings set webhook_secret_encrypted = null where tenant_id = ?",
				merchant.tenant().getId());
		Transaction t = payAndReload();
		worker.runOnce();
		worker.runOnce();

		assertThat(job("WEBHOOK", t).getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void withoutAUrlTheJobEndsSkippedAndNothingIsSent() throws Exception {
		jdbc.update("update tenant_settings set webhook_url = null where tenant_id = ?", merchant.tenant().getId());
		Transaction t = payAndReload();
		worker.runOnce();
		worker.runOnce();

		assertThat(job("WEBHOOK", t).getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void aFinalTransactionCreatedBeforeTheFeatureIsNotBackFilled() throws Exception {
		Transaction legacy = seedTransaction(merchant, "legacy", "9.00", TransactionStatus.APPROVED, Instant.now());
		worker.runOnce();
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", legacy.getId())).isEmpty();
		assertThat(sender.requests).isEmpty();
	}

	// ---------------- the delivery log ----------------

	private List<Map<String, Object>> deliveries() {
		return jdbc.queryForList("select * from webhook_deliveries order by id");
	}

	/** Every row of every table, as text, except the tables that legitimately hold what the tenant configured. */
	private String dumpOf(Set<String> skip) {
		StringBuilder all = new StringBuilder();
		for (String table : jdbc.queryForList("select table_name from information_schema.tables "
				+ "where upper(table_schema) = 'PUBLIC' and table_type = 'BASE TABLE'", String.class)) {
			if (skip.contains(table.toLowerCase())) {
				continue;
			}
			jdbc.queryForList("select * from " + table).forEach(row -> all.append(table).append(row).append("\n"));
		}
		return all.toString();
	}

	@Test
	void everyAttemptWritesExactlyOneDeliveryRowWithOnlyTheAllowedColumns() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		assertThat(deliveries()).as("the charge run delivers nothing").isEmpty();
		sender.behaviour = r -> WebhookSendResult.response(503);
		worker.runOnce();
		makeDueNow(job("WEBHOOK", t));
		sender.behaviour = r -> WebhookSendResult.response(200);
		worker.runOnce();

		String eventId = String.valueOf(job("WEBHOOK", t).getPayload().get("eventId"));
		List<Map<String, Object>> rows = deliveries();
		assertThat(rows).hasSize(2);
		assertThat(rows).extracting(r -> String.valueOf(r.get("event_id"))).containsOnly(eventId);
		assertThat(rows).extracting(r -> ((Number) r.get("attempt_no")).intValue()).containsExactly(1, 2);
		assertThat(rows).extracting(r -> r.get("outcome")).containsExactly("HTTP_ERROR", "OK");
		assertThat(rows).extracting(r -> ((Number) r.get("http_status")).intValue()).containsExactly(503, 200);
		assertThat(rows).extracting(r -> r.get("event_type")).containsOnly("transaction.approved");
		assertThat(rows).extracting(r -> ((Number) r.get("transaction_id")).longValue()).containsOnly(t.getId());
		assertThat(rows).allSatisfy(r -> {
			assertThat(((Number) r.get("duration_ms")).intValue()).isGreaterThanOrEqualTo(0);
			assertThat(r.get("occurred_at")).isNotNull();
		});
		assertThat(jdbc.queryForList("select column_name from information_schema.columns where table_name = 'webhook_deliveries'",
				String.class).stream().map(String::toLowerCase)).containsExactlyInAnyOrder("id", "transaction_id",
						"event_id", "event_type", "attempt_no", "outcome", "http_status", "duration_ms", "occurred_at");
		assertThat(job("WEBHOOK", t).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void everyOutcomeOfTheCommittedFlowIsLoggedAndNeverStoresWhatTheTenantConfiguredOrTheSignature() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		sender.behaviour = r -> WebhookSendResult.timeout();
		worker.runOnce();
		makeDueNow(job("WEBHOOK", t));
		sender.behaviour = r -> {
			throw new IllegalStateException("kaboom " + SECRET + " " + URL);
		};
		worker.runOnce();
		makeDueNow(job("WEBHOOK", t));
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("169.254.169.254"));
		worker.runOnce();

		assertThat(deliveries()).extracting(r -> r.get("outcome")).containsExactly("TIMEOUT", "CONNECTION_ERROR",
				"BLOCKED_ADDRESS");
		String signature = sender.requests.get(0).headers().get("Kodicia-Signature");
		String tables = dumpOf(Set.of("tenant_settings", "flyway_schema_history"));
		assertThat(tables).doesNotContain(SECRET).doesNotContain("private-token-xyz").doesNotContain("hooks.example.com")
				.doesNotContain(URL).doesNotContain(signature).doesNotContain("Kodicia-Signature").doesNotContain("v1=")
				.doesNotContain("kaboom");
		assertThat(allLogs()).doesNotContain(SECRET).doesNotContain("private-token-xyz").doesNotContain("hooks.example.com")
				.doesNotContain(signature);
	}

	@Test
	void aSkippedAttemptIsLoggedWithItsOutcome() throws Exception {
		jdbc.update("update tenant_settings set webhook_url = null where tenant_id = ?", merchant.tenant().getId());
		Transaction t = payAndReload();
		worker.runOnce();
		worker.runOnce();

		assertThat(job("WEBHOOK", t).getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThat(deliveries()).hasSize(1);
		assertThat(deliveries().get(0)).containsEntry("outcome", "SKIPPED_NO_URL").containsEntry("http_status", null);
	}

	@Test
	void aLogWriteThatFailsNeverFailsOrRetriesTheDelivery() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		jdbc.execute("alter table webhook_deliveries add constraint ck_test_block_log check (1 = 0)");
		try {
			worker.runOnce();
		}
		finally {
			jdbc.execute("alter table webhook_deliveries drop constraint ck_test_block_log");
		}

		OutboxJob done = job("WEBHOOK", t);
		assertThat(done.getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(done.getAttempts()).as("not a failed attempt, nothing to retry").isZero();
		assertThat(sender.requests).hasSize(1);
		assertThat(deliveries()).isEmpty();
		assertThat(allLogs()).contains("Could not record a webhook delivery attempt").doesNotContain(SECRET)
				.doesNotContain("private-token-xyz").doesNotContain("hooks.example.com");
		assertThat(worker.runOnce()).isZero();
	}

	@Test
	void neitherTheSecretNorTheUrlNorTheJobColumnsLeakIntoLogsOrErrors() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		sender.behaviour = r -> {
			throw new IllegalStateException("kaboom " + SECRET + " " + URL);
		};
		worker.runOnce();
		sender.behaviour = r -> WebhookSendResult.response(500);
		makeDueNow(job("WEBHOOK", t));
		worker.runOnce();

		String text = allLogs();
		assertThat(text).doesNotContain(SECRET).doesNotContain("private-token-xyz").doesNotContain("hooks.example.com");
		OutboxJob job = job("WEBHOOK", t);
		assertThat(String.valueOf(job.getLastError())).doesNotContain(SECRET).doesNotContain("private-token-xyz");
		assertThat(job.getPayload().toString()).doesNotContain(SECRET).doesNotContain("hooks.example.com");
		assertThat(job.toString()).doesNotContain(SECRET);
		assertThat(jdbc.queryForObject("select payload from outbox_jobs where type = 'WEBHOOK'", String.class))
				.doesNotContain(SECRET);
	}
}
