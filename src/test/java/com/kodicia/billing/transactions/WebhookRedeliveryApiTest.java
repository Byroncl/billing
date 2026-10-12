package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Webhook redelivery (T38b): the merchant views and the merchant redelivery (API key, tenant scoped), the admin variants (platform
 * token, audited), the rules (final transaction, DONE or DEAD job, five per day) and the access rules.
 */
@Import(AdminTokens.class)
public class WebhookRedeliveryApiTest extends ViewsTestSupport {

	static final String ADMIN = "/api/v1/admin/transactions";
	static final String URL_SENTINEL = "https://sentinel-hooks.example.com/in/SENTINEL-PATH-TOKEN";
	static final String SECRET_SENTINEL = "whsec_SENTINEL_SECRET_VALUE";
	static final String PAYLOAD_SENTINEL = "SENTINEL-PAYLOAD-VALUE";
	static final String NOT_FINAL = "The transaction has no final status yet, so there is no webhook to deliver again.";
	static final String IN_FLIGHT = "The webhook is still being delivered. Wait until it succeeds or fails, then ask again.";
	static final String NOT_REDELIVERABLE = "This transaction has no webhook delivery that can be sent again.";
	static final String LIMIT = "At most 5 redeliveries per transaction are allowed every 24 hours.";
	static final List<String> ATTEMPT_FIELDS = List.of("eventId", "attemptNo", "eventType", "outcome", "httpStatus",
			"durationMs", "occurredAt");

	@Autowired
	AdminTokens admin;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository jobs;

	private final ObjectMapper json = new ObjectMapper();

	// ---------------- fixtures ----------------

	private Merchant full() {
		return merchant(ApiKeyScope.TRANSACTIONS_READ, ApiKeyScope.WEBHOOKS_WRITE);
	}

	private Transaction finalTx(Merchant m, String externalId) {
		return seedTransaction(m, externalId, "10.00", TransactionStatus.APPROVED, Instant.now());
	}

	/** The WEBHOOK job of a transaction in the given state (the payload also carries a sentinel that must never come back). */
	private OutboxJob webhookJob(Transaction t, String status) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("eventId", UUID.randomUUID().toString());
		payload.put("type", "transaction." + t.getStatus().name().toLowerCase());
		payload.put("createdAt", Instant.now().toString());
		payload.put("note", PAYLOAD_SENTINEL);
		OutboxJob job = outbox.enqueue("WEBHOOK", t.getId(), payload);
		jdbc.update("update outbox_jobs set status = ?, attempts = ?, last_error = ?, locked_at = ? where id = ?", status,
				"DEAD".equals(status) ? 8 : 1, "DEAD".equals(status) ? "BLOCKED_ADDRESS" : null,
				"PROCESSING".equals(status) ? Timestamp.from(Instant.now()) : null, job.getId());
		em.flush();
		em.clear();
		return jobs.findById(job.getId()).orElseThrow();
	}

	private OutboxJob reload(OutboxJob job) {
		em.clear();
		return jobs.findById(job.getId()).orElseThrow();
	}

	private UUID eventId(OutboxJob job) {
		return UUID.fromString((String) job.getPayload().get("eventId"));
	}

	private void logAttempt(Transaction t, OutboxJob job, int attemptNo, String outcome, Integer httpStatus, Instant at) {
		jdbc.update("insert into webhook_deliveries (transaction_id, event_id, event_type, attempt_no, outcome, http_status, "
				+ "duration_ms, occurred_at) values (?, ?, ?, ?, ?, ?, ?, ?)", t.getId(), eventId(job),
				job.getPayload().get("type"), attemptNo, outcome, httpStatus, 40 + attemptNo, Timestamp.from(at));
	}

	/** Replaces the recorded redelivery times of the job (what the five per day limit counts). */
	private void setRedeliveries(OutboxJob job, Instant... times) {
		OutboxJob stored = jobs.findById(job.getId()).orElseThrow();
		Map<String, Object> payload = new LinkedHashMap<>(stored.getPayload());
		List<Long> epochs = new ArrayList<>();
		for (Instant time : times) {
			epochs.add(time.getEpochSecond());
		}
		payload.put("redeliveries", epochs);
		ReflectionTestUtils.setField(stored, "payload", payload);
		jobs.saveAndFlush(stored);
		em.clear();
	}

	private void setStatus(OutboxJob job, String status) {
		jdbc.update("update outbox_jobs set status = ? where id = ?", status, job.getId());
		em.clear();
	}

	private ResultActions merchantGet(Merchant m, Object publicId) throws Exception {
		return mvc.perform(get(TRANSACTIONS + "/" + publicId + "/webhooks").header(KEY_HEADER, m.apiKey()));
	}

	private ResultActions merchantRedeliver(Merchant m, Object publicId) throws Exception {
		return mvc.perform(post(TRANSACTIONS + "/" + publicId + "/webhooks/redeliver").header(KEY_HEADER, m.apiKey()));
	}

	private ResultActions adminGet(Object publicId) throws Exception {
		return mvc.perform(get(ADMIN + "/" + publicId + "/webhooks").header("Authorization", admin.bearer()));
	}

	private ResultActions adminRedeliver(Object publicId) throws Exception {
		return mvc.perform(post(ADMIN + "/" + publicId + "/webhooks/redeliver").header("Authorization", admin.bearer()));
	}

	private void assertProblem(ResultActions r, int status, String detail) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.detail").value(detail));
	}

	/** The problem document without its {@code instance} (the request path, which differs per call by design). */
	private String problemWithoutInstance(ResultActions r) throws Exception {
		JsonNode node = json.readTree(r.andReturn().getResponse().getContentAsString());
		return node.get("status") + "|" + node.get("title") + "|" + node.get("detail");
	}

	private List<Map<String, Object>> audit() {
		return jdbc.queryForList("select action, target_type, target_public_id, result_code from admin_audit_log order by id");
	}

	private long deliveryRows(Transaction t) {
		return jdbc.queryForObject("select count(*) from webhook_deliveries where transaction_id = ?", Long.class, t.getId());
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	// ---------------- merchant view ----------------

	@Test
	void theMerchantViewListsTheAttemptsOldestFirstWithExactlyTheDocumentedFieldsAndNothingElse() throws Exception {
		Merchant m = full();
		webhookSettings(m, URL_SENTINEL, SECRET_SENTINEL);
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");
		Instant t0 = Instant.parse("2026-01-10T10:00:00Z");
		logAttempt(t, job, 2, "TIMEOUT", null, t0.plusSeconds(60));
		logAttempt(t, job, 1, "HTTP_ERROR", 503, t0);
		logAttempt(t, job, 3, "BLOCKED_ADDRESS", null, t0.plusSeconds(120));

		String body = merchantGet(m, t.getPublicId()).andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.attempts.length()").value(3))
				.andExpect(jsonPath("$.attempts[0].attemptNo").value(1))
				.andExpect(jsonPath("$.attempts[0].eventId").value(eventId(job).toString()))
				.andExpect(jsonPath("$.attempts[0].eventType").value("transaction.approved"))
				.andExpect(jsonPath("$.attempts[0].outcome").value("HTTP_ERROR"))
				.andExpect(jsonPath("$.attempts[0].httpStatus").value(503))
				.andExpect(jsonPath("$.attempts[0].durationMs").value(41))
				.andExpect(jsonPath("$.attempts[0].occurredAt").value(t0.toString()))
				.andExpect(jsonPath("$.attempts[1].outcome").value("TIMEOUT"))
				.andExpect(jsonPath("$.attempts[1].httpStatus").value((Object) null))
				.andExpect(jsonPath("$.attempts[2].outcome").value("BLOCKED_ADDRESS")).andReturn().getResponse()
				.getContentAsString();

		JsonNode root = json.readTree(body);
		assertThat(names(root)).containsExactlyInAnyOrder("transactionId", "attempts");
		assertThat(names(root.get("attempts").get(0))).containsExactlyInAnyOrder(ATTEMPT_FIELDS.toArray(String[]::new));
		assertThat(body).doesNotContain(URL_SENTINEL).doesNotContain("sentinel-hooks").doesNotContain(SECRET_SENTINEL)
				.doesNotContain(PAYLOAD_SENTINEL).doesNotContain(job.getPublicId().toString())
				.doesNotContain("\"id\"").doesNotContain("tenant").doesNotContain("signature");
	}

	@Test
	void aTransactionWithoutAttemptsHasAnEmptyList() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		merchantGet(m, t.getPublicId()).andExpect(status().isOk()).andExpect(jsonPath("$.attempts.length()").value(0));
	}

	@Test
	void theViewKeepsOnlyTheMostRecentTwoHundredAttemptsOldestFirst() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");
		Instant t0 = Instant.parse("2026-01-10T10:00:00Z");
		for (int i = 1; i <= 205; i++) {
			logAttempt(t, job, i, "HTTP_ERROR", 500, t0.plusSeconds(i));
		}
		merchantGet(m, t.getPublicId()).andExpect(status().isOk()).andExpect(jsonPath("$.attempts.length()").value(200))
				.andExpect(jsonPath("$.attempts[0].attemptNo").value(6)).andExpect(jsonPath("$.attempts[199].attemptNo").value(205));
	}

	@Test
	void aTransactionOfAnotherTenantAndAnUnknownOneAreIdenticalNotFoundsOnBothMerchantEndpoints() throws Exception {
		Merchant mine = full();
		Merchant theirs = full();
		Transaction t = finalTx(theirs, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");
		logAttempt(t, job, 1, "TIMEOUT", null, Instant.now());

		String foreign = problemWithoutInstance(merchantGet(mine, t.getPublicId()).andExpect(status().isNotFound()));
		String unknown = problemWithoutInstance(merchantGet(mine, UUID.randomUUID()).andExpect(status().isNotFound()));
		assertThat(foreign).isEqualTo(unknown);
		assertThat(problemWithoutInstance(merchantRedeliver(mine, t.getPublicId()).andExpect(status().isNotFound())))
				.isEqualTo(unknown);
		assertThat(reload(job).getStatus().name()).as("nothing happened to the other tenant's job").isEqualTo("DEAD");
		merchantGet(mine, "not-a-uuid").andExpect(status().isBadRequest());
		merchantRedeliver(mine, "not-a-uuid").andExpect(status().isBadRequest());
	}

	// ---------------- scopes ----------------

	@Test
	void theViewNeedsTransactionsReadAndTheRedeliveryNeedsTheNewWebhooksWriteScope() throws Exception {
		Merchant onlyWrite = merchant(ApiKeyScope.WEBHOOKS_WRITE);
		Transaction t1 = finalTx(onlyWrite, "order-1");
		webhookJob(t1, "DEAD");
		merchantGet(onlyWrite, t1.getPublicId()).andExpect(status().isForbidden());

		Merchant onlyRead = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Transaction t2 = finalTx(onlyRead, "order-2");
		OutboxJob job2 = webhookJob(t2, "DEAD");
		merchantGet(onlyRead, t2.getPublicId()).andExpect(status().isOk());
		merchantRedeliver(onlyRead, t2.getPublicId()).andExpect(status().isForbidden());
		assertThat(reload(job2).getStatus().name()).isEqualTo("DEAD");

		Merchant none = merchant();
		merchantGet(none, finalTx(none, "order-3").getPublicId()).andExpect(status().isForbidden());
	}

	@Test
	void everyScopeThatExistedBeforeTheCatalogGrewCannotRedeliver() throws Exception {
		ApiKeyScope[] old = java.util.Arrays.stream(ApiKeyScope.values()).filter(s -> s != ApiKeyScope.WEBHOOKS_WRITE && s != ApiKeyScope.REFUNDS_WRITE && s != ApiKeyScope.REFUNDS_READ)
				.toArray(ApiKeyScope[]::new);
		assertThat(old).hasSize(8);
		Merchant m = merchant(old);
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");

		merchantRedeliver(m, t.getPublicId()).andExpect(status().isForbidden());

		assertThat(reload(job).getStatus().name()).isEqualTo("DEAD");
	}

	@Test
	void withoutAKeyBothMerchantEndpointsAre401() throws Exception {
		UUID id = UUID.randomUUID();
		mvc.perform(get(TRANSACTIONS + "/" + id + "/webhooks")).andExpect(status().isUnauthorized());
		mvc.perform(post(TRANSACTIONS + "/" + id + "/webhooks/redeliver")).andExpect(status().isUnauthorized());
	}

	// ---------------- merchant redelivery: the rules ----------------

	@Test
	void aDoneWebhookOfAFinalTransactionIsResetToPendingKeepingTheEventAndNothingIsAudited() throws Exception {
		Merchant m = full();
		webhookSettings(m, URL_SENTINEL, SECRET_SENTINEL);
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DONE");
		logAttempt(t, job, 1, "OK", 200, Instant.now().minusSeconds(60));
		Instant before = Instant.now();

		String body = merchantRedeliver(m, t.getPublicId()).andExpect(status().isAccepted())
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.eventId").value(eventId(job).toString()))
				.andExpect(jsonPath("$.status").value("QUEUED")).andReturn().getResponse().getContentAsString();

		OutboxJob after = reload(job);
		assertThat(after.getStatus().name()).isEqualTo("PENDING");
		assertThat(after.getAttempts()).isZero();
		assertThat(after.getLastError()).isNull();
		assertThat(after.getNextAttemptAt()).isBetween(before.minusSeconds(2), Instant.now().plusSeconds(2));
		assertThat(after.getPayload()).containsEntry("eventId", job.getPayload().get("eventId"))
				.containsEntry("type", job.getPayload().get("type")).containsEntry("createdAt", job.getPayload().get("createdAt"));
		assertThat(deliveryRows(t)).as("the delivery log only grows when the worker sends").isEqualTo(1);
		assertThat(audit()).as("merchant redeliveries are not staff actions").isEmpty();
		assertThat(names(json.readTree(body))).containsExactlyInAnyOrder("transactionId", "eventId", "status");
		assertThat(body).doesNotContain(URL_SENTINEL).doesNotContain(SECRET_SENTINEL).doesNotContain(PAYLOAD_SENTINEL)
				.doesNotContain(job.getPublicId().toString());
	}

	@Test
	void aDeadWebhookCanBeRedeliveredToo() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");

		merchantRedeliver(m, t.getPublicId()).andExpect(status().isAccepted());

		assertThat(reload(job).getStatus().name()).isEqualTo("PENDING");
		assertThat(reload(job).getAttempts()).isZero();
	}

	@Test
	void whileTheWebhookIsPendingOrProcessingTheAnswerIs409WithOneFixedSentenceAndNothingChanges() throws Exception {
		Merchant m = full();
		for (String state : List.of("PENDING", "PROCESSING")) {
			Transaction t = finalTx(m, "order-" + state);
			OutboxJob job = webhookJob(t, state);
			assertProblem(merchantRedeliver(m, t.getPublicId()), 409, IN_FLIGHT);
			assertThat(reload(job).getStatus().name()).isEqualTo(state);
			assertThat(reload(job).getPayload()).doesNotContainKey("redeliveries");
		}
	}

	@Test
	void aSkippedOrMissingWebhookCannotBeRedelivered() throws Exception {
		Merchant m = full();
		Transaction skipped = finalTx(m, "order-1");
		OutboxJob job = webhookJob(skipped, "SKIPPED");
		assertProblem(merchantRedeliver(m, skipped.getPublicId()), 409, NOT_REDELIVERABLE);
		assertThat(reload(job).getStatus().name()).isEqualTo("SKIPPED");

		Transaction noJob = finalTx(m, "order-2");
		assertProblem(merchantRedeliver(m, noJob.getPublicId()), 409, NOT_REDELIVERABLE);
	}

	@Test
	void aTransactionThatIsNotFinalIsRefusedBeforeAnythingElse() throws Exception {
		Merchant m = full();
		for (TransactionStatus status : List.of(TransactionStatus.PENDING, TransactionStatus.QUEUED,
				TransactionStatus.AWAITING_PAYMENT)) {
			Transaction t = seedTransaction(m, "order-" + status, "5.00", status, Instant.now());
			assertProblem(merchantRedeliver(m, t.getPublicId()), 409, NOT_FINAL);
		}
	}

	// ---------------- the five per day limit ----------------

	@Test
	void fiveRedeliveriesAreAcceptedAndTheSixthIsRefusedWithAFixedSentence() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DONE");

		for (int i = 1; i <= 5; i++) {
			merchantRedeliver(m, t.getPublicId()).andExpect(status().isAccepted());
			setStatus(job, i % 2 == 0 ? "DEAD" : "DONE");
		}
		assertProblem(merchantRedeliver(m, t.getPublicId()), 409, LIMIT);
		assertThat(reload(job).getStatus().name()).as("the refused one changed nothing").isIn("DEAD", "DONE");
	}

	@Test
	void theLimitIsPerTransactionAndSharedByMerchantAndStaff() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DONE");
		Transaction other = finalTx(m, "order-2");
		OutboxJob otherJob = webhookJob(other, "DONE");
		for (int i = 1; i <= 3; i++) {
			merchantRedeliver(m, t.getPublicId()).andExpect(status().isAccepted());
			setStatus(job, "DONE");
		}
		for (int i = 1; i <= 2; i++) {
			adminRedeliver(t.getPublicId()).andExpect(status().isAccepted());
			setStatus(job, "DONE");
		}

		assertProblem(merchantRedeliver(m, t.getPublicId()), 409, LIMIT);
		assertProblem(adminRedeliver(t.getPublicId()), 409, LIMIT);
		merchantRedeliver(m, other.getPublicId()).andExpect(status().isAccepted());
		assertThat(reload(otherJob).getStatus().name()).isEqualTo("PENDING");
		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("OK", "OK", "RATE_LIMITED");
	}

	@Test
	void theWindowIsTwentyFourHoursAndSlidesAtTheBoundary() throws Exception {
		Merchant m = full();
		Instant now = Instant.now();
		Duration day = Duration.ofHours(24);
		Transaction inside = finalTx(m, "order-inside");
		OutboxJob insideJob = webhookJob(inside, "DONE");
		// Five redeliveries, the oldest just inside the window: still refused.
		setRedeliveries(insideJob, now.minus(day).plusSeconds(30), now.minusSeconds(3000), now.minusSeconds(2000),
				now.minusSeconds(1000), now.minusSeconds(10));
		assertProblem(merchantRedeliver(m, inside.getPublicId()), 409, LIMIT);

		Transaction slid = finalTx(m, "order-slid");
		OutboxJob slidJob = webhookJob(slid, "DONE");
		// The oldest of five slipped out of the window 30 seconds ago: one more is allowed...
		setRedeliveries(slidJob, now.minus(day).minusSeconds(30), now.minusSeconds(3000), now.minusSeconds(2000),
				now.minusSeconds(1000), now.minusSeconds(10));
		merchantRedeliver(m, slid.getPublicId()).andExpect(status().isAccepted());
		setStatus(slidJob, "DONE");
		// ...and the list never keeps entries older than the window, so it holds five again and the next is refused.
		assertProblem(merchantRedeliver(m, slid.getPublicId()), 409, LIMIT);
		assertThat((List<?>) reload(slidJob).getPayload().get("redeliveries")).hasSize(5);
	}

	// ---------------- admin ----------------

	@Test
	void theAdminViewShowsAnyTenantsAttemptsWithTheSameShape() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");
		logAttempt(t, job, 1, "BLOCKED_ADDRESS", null, Instant.parse("2026-01-10T10:00:00Z"));

		String body = adminGet(t.getPublicId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.attempts[0].outcome").value("BLOCKED_ADDRESS"))
				.andExpect(jsonPath("$.attempts[0].attemptNo").value(1)).andReturn().getResponse().getContentAsString();

		assertThat(names(json.readTree(body).get("attempts").get(0))).containsExactlyInAnyOrder(
				ATTEMPT_FIELDS.toArray(String[]::new));
		assertThat(body).doesNotContain(PAYLOAD_SENTINEL).doesNotContain(job.getPublicId().toString());
		adminGet(UUID.randomUUID()).andExpect(status().isNotFound());
		adminGet("not-a-uuid").andExpect(status().isBadRequest());
	}

	@Test
	void anAdminRedeliveryWritesOneAuditRowInTheSameTransactionAndCountsTowardsTheLimit() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");

		adminRedeliver(t.getPublicId()).andExpect(status().isAccepted())
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.eventId").value(eventId(job).toString())).andExpect(jsonPath("$.status").value("QUEUED"));

		assertThat(reload(job).getStatus().name()).isEqualTo("PENDING");
		List<Map<String, Object>> rows = audit();
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0)).containsEntry("action", "WEBHOOK_REDELIVER").containsEntry("target_type", "TRANSACTION")
				.containsEntry("result_code", "OK");
		assertThat(rows.get(0).get("target_public_id").toString()).isEqualTo(t.getPublicId().toString());
		assertThat(audit().toString()).doesNotContain(PAYLOAD_SENTINEL);
		mvc.perform(get("/api/v1/admin/ops/audit?action=WEBHOOK_REDELIVER").header("Authorization", admin.bearer()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.content[0].action").value("WEBHOOK_REDELIVER"))
				.andExpect(jsonPath("$.content[0].targetPublicId").value(t.getPublicId().toString()));
	}

	@Test
	void everyRefusalOfAnAdminRedeliveryIsAuditedWithItsFixedResultCodeAndAnUnknownTransactionIsNot() throws Exception {
		Merchant m = full();
		Transaction pending = seedTransaction(m, "order-p", "5.00", TransactionStatus.PENDING, Instant.now());
		Transaction inFlight = finalTx(m, "order-f");
		webhookJob(inFlight, "PENDING");
		Transaction skipped = finalTx(m, "order-s");
		webhookJob(skipped, "SKIPPED");
		Transaction limited = finalTx(m, "order-l");
		OutboxJob limitedJob = webhookJob(limited, "DONE");
		setRedeliveries(limitedJob, Instant.now().minusSeconds(50), Instant.now().minusSeconds(40),
				Instant.now().minusSeconds(30), Instant.now().minusSeconds(20), Instant.now().minusSeconds(10));

		assertProblem(adminRedeliver(pending.getPublicId()), 409, NOT_FINAL);
		assertProblem(adminRedeliver(inFlight.getPublicId()), 409, IN_FLIGHT);
		assertProblem(adminRedeliver(skipped.getPublicId()), 409, NOT_REDELIVERABLE);
		assertProblem(adminRedeliver(limited.getPublicId()), 409, LIMIT);
		Transaction noJob = finalTx(m, "order-n");
		assertProblem(adminRedeliver(noJob.getPublicId()), 409, NOT_REDELIVERABLE);
		adminRedeliver(UUID.randomUUID()).andExpect(status().isNotFound());

		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("TRANSACTION_NOT_FINAL", "JOB_IN_FLIGHT",
				"JOB_SKIPPED", "RATE_LIMITED", "NO_WEBHOOK_JOB");
		assertThat(audit()).extracting(r -> r.get("action")).containsOnly("WEBHOOK_REDELIVER");
	}

	// ---------------- admin access ----------------

	private static List<MockHttpServletRequestBuilder> adminEndpoints() {
		UUID id = UUID.randomUUID();
		return List.of(get(ADMIN + "/" + id + "/webhooks"), post(ADMIN + "/" + id + "/webhooks/redeliver"));
	}

	@Test
	void aTenantTokenIs403AndNoTokenIs401OnBothAdminEndpoints() throws Exception {
		for (MockHttpServletRequestBuilder req : adminEndpoints()) {
			mvc.perform(req.header("Authorization", "Bearer " + admin.tenantToken())).andExpect(status().isForbidden());
		}
		UUID id = UUID.randomUUID();
		for (String path : List.of(ADMIN + "/" + id + "/webhooks", ADMIN + "/" + id + "/webhooks/redeliver")) {
			for (MockHttpServletRequestBuilder req : List.of(get(path), post(path), put(path), patch(path), delete(path))) {
				mvc.perform(req).andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"));
			}
		}
	}

	@Test
	void anApiKeyIsNotAnAdminCredentialAndAnActionWithoutATokenChangesNothing() throws Exception {
		Merchant m = full();
		Transaction t = finalTx(m, "order-1");
		OutboxJob job = webhookJob(t, "DEAD");
		mvc.perform(post(ADMIN + "/" + t.getPublicId() + "/webhooks/redeliver").header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isUnauthorized());
		assertThat(reload(job).getStatus().name()).isEqualTo("DEAD");
		assertThat(audit()).isEmpty();
	}

	@Test
	void lookAlikePrefixesFailClosed() throws Exception {
		UUID id = UUID.randomUUID();
		for (String prefix : List.of("/api/v1/admin-not", "/api/v1/administrator", "/api/v1/admins", "/api/v1/admin-ops")) {
			for (String tail : List.of("/transactions/" + id + "/webhooks", "/transactions/" + id + "/webhooks/redeliver")) {
				mvc.perform(get(prefix + tail)).andExpect(status().isUnauthorized());
				mvc.perform(post(prefix + tail)).andExpect(status().isUnauthorized());
			}
		}
	}
}
