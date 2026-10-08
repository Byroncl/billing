package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.observability.BusinessGauges;
import com.kodicia.billing.ops.AdminAction;
import com.kodicia.billing.ops.AuditResult;
import com.kodicia.billing.ops.OutboxOpsService;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.payphone.PayphoneApi;
import com.kodicia.billing.transactions.webhook.WebhookJobHandler;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

/**
 * T39a: every business metric appears with the right name and labels after the matching flow (real stack, fake Payphone,
 * fake webhook ports), and the full scrape never carries a value that identifies a tenant, a person or a credential.
 * Counters are compared as deltas: the registry is shared by every test of the JVM.
 */
@AutoConfigureMetrics
@TestPropertySource(properties = { "kodicia.gateways.payphone.links-per-minute=0", "kodicia.gateways.payphone.status-per-minute=0" })
public class MetricsFlowsTest extends PayphoneTestSupport {

	static final String SENTINEL_WEBHOOK_URL = "https://sentinel-hooks.example.com/in/SENTINEL-URL-TOKEN?k=SENTINEL-QUERY";
	static final String SENTINEL_WEBHOOK_SECRET = "whsec_SENTINEL_SECRET_VALUE";
	static final String SENTINEL_IDEM = "IDEM-SENTINEL-KEY-777";
	static final String SENTINEL_PASSWORD = "SENTINEL password horse staple";

	@Autowired
	PrometheusMeterRegistry prom;
	@Autowired
	BusinessGauges gauges;
	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	WebhookJobHandler webhookHandler;
	@Autowired
	PayphoneApi payphoneApi;
	@Autowired
	OutboxService outbox;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	OutboxOpsService opsService;
	@Autowired
	com.kodicia.billing.ops.WebhookRedeliveryService redelivery;
	@Autowired
	jakarta.persistence.EntityManager em;

	private double counter(String name, String... tags) {
		Counter c = prom.find(name).tags(tags).counter();
		return c == null ? 0 : c.count();
	}

	private long timerCount(String name, String... tags) {
		Timer t = prom.find(name).tags(tags).timer();
		return t == null ? 0 : t.count();
	}

	private double gaugeOrZero(String name, String... tags) {
		Gauge g = prom.find(name).tags(tags).gauge();
		return g == null ? 0 : g.value();
	}

	private double gauge(String name, String... tags) {
		Gauge g = prom.find(name).tags(tags).gauge();
		assertThat(g).as("gauge %s %s", name, List.of(tags)).isNotNull();
		return g.value();
	}

	// ---- business gauges ----

	@Test
	void transactionGaugesCountTheLast24HoursAndTheInFlightOnes() {
		Merchant m = merchantWithAdapter();
		gauges.refresh();
		double approved = gauge("kodicia.transactions", "status", "APPROVED");
		double failed = gauge("kodicia.transactions", "status", "FAILED");
		double pending = gauge("kodicia.transactions.in.flight", "status", "PENDING");
		double queued = gauge("kodicia.transactions.in.flight", "status", "QUEUED");
		double awaiting = gauge("kodicia.transactions.in.flight", "status", "AWAITING_PAYMENT");
		double depth = gaugeOrZero("kodicia.payment.queue.depth", "gateway", m.code());

		Instant now = Instant.now();
		seedTransaction(m, "g-1", "10.00", TransactionStatus.APPROVED, now.minusSeconds(60));
		seedTransaction(m, "g-2", "10.00", TransactionStatus.APPROVED, now.minus(Duration.ofHours(48)));
		seedTransaction(m, "g-3", "10.00", TransactionStatus.FAILED, now.minusSeconds(120));
		seedTransaction(m, "g-4", "10.00", TransactionStatus.PENDING, now.minus(Duration.ofMinutes(45)));
		seedTransaction(m, "g-5", "10.00", TransactionStatus.QUEUED, now.minus(Duration.ofMinutes(10)));
		seedTransaction(m, "g-6", "10.00", TransactionStatus.AWAITING_PAYMENT, now.minus(Duration.ofMinutes(5)));
		gauges.refresh();

		assertThat(gauge("kodicia.transactions", "status", "APPROVED")).isEqualTo(approved + 1);
		assertThat(gauge("kodicia.transactions", "status", "FAILED")).isEqualTo(failed + 1);
		assertThat(gauge("kodicia.transactions.in.flight", "status", "PENDING")).isEqualTo(pending + 1);
		assertThat(gauge("kodicia.transactions.in.flight", "status", "QUEUED")).isEqualTo(queued + 1);
		assertThat(gauge("kodicia.transactions.in.flight", "status", "AWAITING_PAYMENT")).isEqualTo(awaiting + 1);
		assertThat(gaugeOrZero("kodicia.payment.queue.depth", "gateway", m.code())).isEqualTo(depth + 1);
		assertThat(gauge("kodicia.oldest.in.flight.seconds")).isGreaterThanOrEqualTo(45 * 60);
		for (TransactionStatus s : TransactionStatus.values()) {
			assertThat(prom.find("kodicia.transactions").tag("status", s.name()).gauge()).as(s.name()).isNotNull();
		}
	}

	@Test
	void outboxGaugesCountPendingProcessingAndDeadJobsAndTheAgeOfTheOldestDueOne() {
		gauges.refresh();
		double pending = gauge("kodicia.outbox.jobs", "type", "WEBHOOK", "status", "PENDING");
		double dead = gauge("kodicia.outbox.dead.jobs", "type", "WEBHOOK");

		OutboxJob due = outbox.enqueue("WEBHOOK", 910001L, Map.of("x", 1));
		OutboxJob future = outbox.enqueue("WEBHOOK", 910002L, Map.of("x", 1));
		OutboxJob deadJob = outbox.enqueue("WEBHOOK", 910003L, Map.of("x", 1));
		jdbc.update("update outbox_jobs set next_attempt_at = ? where id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(10))), due.getId());
		jdbc.update("update outbox_jobs set next_attempt_at = ? where id = ?",
				Timestamp.from(Instant.now().plus(Duration.ofHours(2))), future.getId());
		jdbc.update("update outbox_jobs set status = 'DEAD' where id = ?", deadJob.getId());
		gauges.refresh();

		assertThat(gauge("kodicia.outbox.jobs", "type", "WEBHOOK", "status", "PENDING")).isEqualTo(pending + 2);
		assertThat(gauge("kodicia.outbox.dead.jobs", "type", "WEBHOOK")).isEqualTo(dead + 1);
		assertThat(gauge("kodicia.outbox.jobs", "type", "WEBHOOK", "status", "DEAD")).isGreaterThanOrEqualTo(1);
		assertThat(gauge("kodicia.outbox.oldest.due.seconds", "type", "WEBHOOK")).isGreaterThanOrEqualTo(600);
	}

	// ---- hooks ----

	@Test
	void payphoneCallsAreTimedByOperationAndOutcome() throws Exception {
		Merchant m = payphoneMerchant();
		String[] ok = { "provider", "payphone", "operation", "create_link", "outcome", "ok" };
		String[] s5xx = { "provider", "payphone", "operation", "create_link", "outcome", "http_5xx" };
		String[] s4xx = { "provider", "payphone", "operation", "create_link", "outcome", "http_4xx" };
		String[] limited = { "provider", "payphone", "operation", "create_link", "outcome", "rate_limited" };
		long before = timerCount("kodicia.provider.calls", ok);
		long before5xx = timerCount("kodicia.provider.calls", s5xx);
		long before4xx = timerCount("kodicia.provider.calls", s4xx);
		long beforeLimited = timerCount("kodicia.provider.calls", limited);

		pay(seedOpenSession(m, "10.00").token()).andExpect(status().isOk());
		assertThat(timerCount("kodicia.provider.calls", ok)).isEqualTo(before + 1);

		PAYPHONE.createLink = r -> Reply.status(503);
		pay(seedOpenSession(m, "10.00").token());
		assertThat(timerCount("kodicia.provider.calls", s5xx)).isEqualTo(before5xx + 1);

		PAYPHONE.createLink = r -> Reply.status(429);
		pay(seedOpenSession(m, "10.00").token());
		assertThat(timerCount("kodicia.provider.calls", limited)).isEqualTo(beforeLimited + 1);

		PAYPHONE.createLink = r -> Reply.status(422);
		pay(seedOpenSession(m, "10.00").token());
		assertThat(timerCount("kodicia.provider.calls", s4xx)).isEqualTo(before4xx + 1);

		String[] lookup = { "provider", "payphone", "operation", "lookup_sale", "outcome", "ok" };
		long beforeLookup = timerCount("kodicia.provider.calls", lookup);
		payphoneApi.lookupByClientRef("t", "REF");
		assertThat(timerCount("kodicia.provider.calls", lookup)).isEqualTo(beforeLookup + 1);
	}

	@Test
	void webhookDeliveriesAreCountedByResult() {
		Merchant m = merchantWithAdapter();
		webhookSettings(m, SENTINEL_WEBHOOK_URL, SENTINEL_WEBHOOK_SECRET);
		Transaction t = seedTransaction(m, "order-77", "10.50", TransactionStatus.APPROVED, Instant.now());
		Merchant unconfigured = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Transaction skipped = seedTransaction(unconfigured, "order-78", "10.50", TransactionStatus.APPROVED,
				Instant.now());
		String[] results = { "ok", "http_error", "timeout", "blocked_address", "skipped" };
		Map<String, Double> before = new LinkedHashMap<>();
		for (String r : results) {
			before.put(r, counter("kodicia.webhook.deliveries", "result", r));
		}

		sender.behaviour = r -> WebhookSendResult.response(200);
		assertThat(webhookHandler.handle(job(t)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		sender.behaviour = r -> WebhookSendResult.response(503);
		webhookHandler.handle(job(t));
		sender.behaviour = r -> WebhookSendResult.timeout();
		webhookHandler.handle(job(t));
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("10.0.0.5"));
		webhookHandler.handle(job(t));
		resolver.reset();
		webhookHandler.handle(job(skipped));

		for (String r : results) {
			assertThat(counter("kodicia.webhook.deliveries", "result", r)).as(r).isEqualTo(before.get(r) + 1);
		}
	}

	@Test
	void adminActionsAreCountedByActionAndRefusedActionsAreNot() {
		PlatformUser staff = platformUsers.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com",
				encoder.encode(SENTINEL_PASSWORD), "Sta", "Ff"));
		for (AdminAction action : AdminAction.values()) {
			assertThat(prom.find("kodicia.admin.actions").tag("action", action.name()).counter()).as(action.name())
					.isNotNull();
		}
		Merchant m = merchantWithAdapter();
		Transaction t = seedTransaction(m, "order-80", "1.00", TransactionStatus.FAILED, Instant.now());
		OutboxJob job = outbox.enqueue("WEBHOOK", t.getId(), Map.of("x", 1));
		double retries = counter("kodicia.admin.actions", "action", "OUTBOX_RETRY");
		double cancels = counter("kodicia.admin.actions", "action", "OUTBOX_CANCEL");

		assertThat(opsService.retry(job.getPublicId(), staff.getPublicId()).result()).isEqualTo(AuditResult.OK);
		assertThat(opsService.cancel(job.getPublicId(), staff.getPublicId()).result()).isEqualTo(AuditResult.OK);
		assertThat(opsService.cancel(job.getPublicId(), staff.getPublicId()).result())
				.isEqualTo(AuditResult.STATE_NOT_ALLOWED);

		assertThat(counter("kodicia.admin.actions", "action", "OUTBOX_RETRY")).isEqualTo(retries + 1);
		assertThat(counter("kodicia.admin.actions", "action", "OUTBOX_CANCEL")).as("the refused cancel is not counted")
				.isEqualTo(cancels + 1);
	}

	@Test
	void webhookRedeliveriesArePreRegisteredAtZeroAndCountedOnlyWhenAccepted() {
		assertThat(prom.find("kodicia.webhook.redeliveries").counter()).as("pre-registered at zero").isNotNull();
		assertThat(prom.scrape()).contains("kodicia_webhook_redeliveries_total ");
		PlatformUser staff = platformUsers.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com",
				encoder.encode(SENTINEL_PASSWORD), "Sta", "Ff"));
		Merchant m = merchantWithAdapter();
		Transaction done = seedTransaction(m, "order-90", "1.00", TransactionStatus.APPROVED, Instant.now());
		OutboxJob job = outbox.enqueue("WEBHOOK", done.getId(), Map.of("eventId", UUID.randomUUID().toString(), "type",
				"transaction.approved", "createdAt", Instant.now().toString()));
		jdbc.update("update outbox_jobs set status = 'DONE' where id = ?", job.getId());
		em.flush();
		em.clear();
		Transaction pending =seedTransaction(m, "order-91", "1.00", TransactionStatus.PENDING, Instant.now());
		double before = counter("kodicia.webhook.redeliveries");
		double actions = counter("kodicia.admin.actions", "action", "WEBHOOK_REDELIVER");

		assertThat(redelivery.redeliverByStaff(staff.getPublicId(), pending.getPublicId()).result())
				.isEqualTo(AuditResult.TRANSACTION_NOT_FINAL);
		assertThat(counter("kodicia.webhook.redeliveries")).as("a refusal is not counted").isEqualTo(before);

		assertThat(redelivery.redeliverByStaff(staff.getPublicId(), done.getPublicId()).result()).isEqualTo(AuditResult.OK);
		assertThat(counter("kodicia.webhook.redeliveries")).isEqualTo(before + 1);
		assertThat(counter("kodicia.admin.actions", "action", "WEBHOOK_REDELIVER")).isEqualTo(actions + 1);

		jdbc.update("update outbox_jobs set status = 'DONE' where id = ?", job.getId());
		em.clear();
		assertThat(redelivery.redeliverForTenant(m.tenant().getId(), done.getPublicId()).result()).isEqualTo(AuditResult.OK);
		assertThat(counter("kodicia.webhook.redeliveries")).as("merchant redeliveries count too").isEqualTo(before + 2);
		assertThat(counter("kodicia.admin.actions", "action", "WEBHOOK_REDELIVER")).as("but they are not staff actions")
				.isEqualTo(actions + 1);
	}

	@Test
	void loginFailuresAreCountedByKindAndSuccessIsNot() throws Exception {
		String email = "staff-" + UUID.randomUUID() + "@kodicia.com";
		platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode(SENTINEL_PASSWORD), "Sta", "Ff"));
		double platform = counter("kodicia.login.failures", "kind", "platform");
		double tenant = counter("kodicia.login.failures", "kind", "tenant");

		login("/api/v1/auth/platform/login", email, SENTINEL_PASSWORD).andExpect(status().isOk());
		assertThat(counter("kodicia.login.failures", "kind", "platform")).isEqualTo(platform);
		login("/api/v1/auth/platform/login", email, "wrong-password-xyz").andExpect(status().isUnauthorized());
		assertThat(counter("kodicia.login.failures", "kind", "platform")).isEqualTo(platform + 1);
		login("/api/v1/auth/tenant/login", "nobody@acme.com", "wrong-password-xyz").andExpect(status().isUnauthorized());
		assertThat(counter("kodicia.login.failures", "kind", "tenant")).isEqualTo(tenant + 1);
		assertThat(LoginKind.values()).hasSize(2);
	}

	@Test
	void idempotencyReplaysAreCounted() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
		double before = counter("kodicia.idempotency.replays");
		String body = "{\"externalId\":\"user-42\",\"amount\":10.00,\"gatewayCode\":\"" + m.code() + "\"}";
		for (int i = 0; i < 2; i++) {
			mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey()).header("Idempotency-Key", SENTINEL_IDEM)
					.contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is2xxSuccessful());
		}
		assertThat(counter("kodicia.idempotency.replays")).isEqualTo(before + 1);
	}

	// ---- cardinality ----

	@Test
	void theFullScrapeNeverCarriesTenantPersonOrCredentialValues() throws Exception {
		Merchant m = payphoneMerchant();
		webhookSettings(m, SENTINEL_WEBHOOK_URL, SENTINEL_WEBHOOK_SECRET);
		String email = "sentinel-staff-" + UUID.randomUUID() + "@kodicia.com";
		platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode(SENTINEL_PASSWORD), "Sta", "Ff"));
		Seeded s = seedOpenSession(m, "10.00");
		pay(s.token()).andExpect(status().isOk());
		Transaction t = onlyTransactionOf(m);
		login("/api/v1/auth/platform/login", email, SENTINEL_PASSWORD).andExpect(status().isOk());
		login("/api/v1/auth/platform/login", email, "wrong").andExpect(status().isUnauthorized());
		String body = "{\"externalId\":\"user-42\",\"amount\":10.00,\"gatewayCode\":\"" + m.code() + "\"}";
		for (int i = 0; i < 2; i++) {
			mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey()).header("Idempotency-Key", SENTINEL_IDEM)
					.contentType(MediaType.APPLICATION_JSON).content(body));
		}
		sender.behaviour = r -> WebhookSendResult.response(200);
		webhookHandler.handle(job(seedTransaction(m, "order-77", "10.50", TransactionStatus.APPROVED, Instant.now())));
		gauges.refresh();

		String scrape = prom.scrape();
		assertThat(scrape).contains("kodicia_transactions{").contains("kodicia_provider_calls_seconds_count{")
				.contains("kodicia_webhook_deliveries_total{").contains("kodicia_login_failures_total{")
				.contains("kodicia_ratelimit_requests_total{").contains("kodicia_login_lockouts_started_total ")
				.contains("kodicia_admin_actions_total{").contains("kodicia_webhook_redeliveries_total ");
		assertThat(scrape).doesNotContain(email).doesNotContain(SENTINEL_PASSWORD).doesNotContain(TOKEN)
				.doesNotContain(STORE).doesNotContain(s.token()).doesNotContain(m.apiKey()).doesNotContain(m.publicKey())
				.doesNotContain(m.tenant().getSlug()).doesNotContain(m.tenant().getName())
				.doesNotContain(t.getPublicId().toString()).doesNotContain(SENTINEL_IDEM)
				.doesNotContain("SENTINEL").doesNotContain("sentinel").doesNotContain("user-42").doesNotContain("order-77");
		assertThat(scrape).doesNotContainPattern("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
				.doesNotContainPattern("[A-Za-z0-9._-]+@[A-Za-z0-9-]+\\.[a-z]+")
				.doesNotContainPattern("=\"\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\"")
				.doesNotContainPattern("uri=\"[^\"]*/\\d+[^\"]*\"");

		// The label NAMES of our own series are a closed set of bounded dimensions.
		Matcher series = Pattern.compile("(?m)^(kodicia_[a-z_0-9]+)\\{([^}]*)\\}").matcher(scrape);
		int seen = 0;
		while (series.find()) {
			seen++;
			Matcher label = Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)=\"").matcher(series.group(2));
			while (label.find()) {
				assertThat(label.group(1)).as(series.group(1)).isIn("status", "type", "gateway", "provider",
						"operation", "outcome", "result", "kind", "le", "bucket", "action");
			}
		}
		// bucket values (rate limiter) come from the fixed bucket-name set only
		Matcher bucket = Pattern.compile("kodicia_ratelimit_requests_total\\{bucket=\"([^\"]*)\"").matcher(scrape);
		List<String> buckets = new java.util.ArrayList<>(com.kodicia.billing.ratelimit.RateLimitBuckets.ALL);
		buckets.add(com.kodicia.billing.ratelimit.RateLimitBuckets.LOGIN_LOCKOUT);
		while (bucket.find()) {
			assertThat(bucket.group(1)).isIn(buckets);
		}
		assertThat(seen).isGreaterThan(10);
	}

	// ---- helpers ----

	private org.springframework.test.web.servlet.ResultActions login(String path, String email, String password)
			throws Exception {
		return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
	}

	private OutboxJob job(Transaction t) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("eventId", UUID.randomUUID().toString());
		payload.put("type", "transaction." + t.getStatus().name().toLowerCase());
		payload.put("createdAt", "2026-03-04T05:00:00Z");
		return OutboxJob.create("WEBHOOK", t.getId(), payload, 8, Instant.now());
	}
}
