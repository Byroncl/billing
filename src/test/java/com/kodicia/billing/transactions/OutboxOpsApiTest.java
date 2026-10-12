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

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.ops.AdminAuditLog;
import com.kodicia.billing.ops.AdminAuditLogRepository;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.lang.reflect.Method;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
 * The outbox operations of the admin API ({@code /api/v1/admin/ops/outbox}) and the staff audit trail
 * ({@code /api/v1/admin/ops/audit}) over the real stack with a platform token: summary, list filters, detail, retry and cancel
 * rules, the audit row of every action, immutability, statement counts and the access rules.
 */
@Import(AdminTokens.class)
public class OutboxOpsApiTest extends ViewsTestSupport {

	static final String OPS = "/api/v1/admin/ops/outbox";
	static final String AUDIT = "/api/v1/admin/ops/audit";
	static final String SENTINEL = "SENTINEL-PAYLOAD-VALUE";
	static final List<String> JOB_FIELDS = List.of("publicId", "type", "status", "attempts", "maxAttempts", "nextAttemptAt",
			"lockedAt", "deadlineAt", "lastError", "createdAt", "updatedAt", "transactionPublicId", "tenantPublicId",
			"tenantName", "tenantSlug");
	static final String ONLY_PENDING_OR_DEAD_RETRY = "Only PENDING or DEAD jobs can be retried.";
	static final String ONLY_PENDING_OR_DEAD_CANCEL = "Only PENDING or DEAD jobs can be canceled.";
	static final String TRANSACTION_IS_FINAL = "The transaction of this job is already final: retrying it could not change anything.";

	@Autowired
	AdminTokens admin;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	AdminAuditLogRepository auditLog;

	private final ObjectMapper json = new ObjectMapper();

	/**
	 * <pre>
	 * Alpha Co: ta1 APPROVED (final), ta2 PENDING        Beta Co: tb1 FAILED (final)
	 * j1 WEBHOOK  ta1 DEAD        j2 WEBHOOK  tb1 PENDING due 30 min ago, 2 attempts
	 * j3 CHARGE   ta2 PENDING due 5 min ago               j4 VERIFY   ta2 DONE
	 * j5 CHARGE   ta1 DEAD (transaction final)            j6 INITIATE_LINK ta2 PROCESSING
	 * j7 VERIFY   tb1 SKIPPED     j8 VERIFY ta1 DEAD (final)     j9 INITIATE_LINK ta1 DEAD (final)
	 * </pre>
	 */
	record Data(Merchant alpha, Merchant beta, Transaction ta1, Transaction ta2, Transaction tb1, OutboxJob j1, OutboxJob j2,
			OutboxJob j3, OutboxJob j4, OutboxJob j5, OutboxJob j6, OutboxJob j7, OutboxJob j8, OutboxJob j9) {
	}

	Data seed() {
		Merchant alpha = namedMerchant("Alpha Co");
		Merchant beta = namedMerchant("Beta Co");
		Instant now = Instant.now();
		Transaction ta1 = seedTransaction(alpha, "a-1", "10.00", TransactionStatus.APPROVED, now.minusSeconds(3600));
		Transaction ta2 = seedTransaction(alpha, "a-2", "20.00", TransactionStatus.PENDING, now.minusSeconds(3000));
		Transaction tb1 = seedTransaction(beta, "b-1", "30.00", TransactionStatus.FAILED, now.minusSeconds(2000));
		OutboxJob j1 = job(ta1, "WEBHOOK", "DEAD", 8, now.minusSeconds(7200), "HTTP_503");
		OutboxJob j2 = job(tb1, "WEBHOOK", "PENDING", 2, now.minus(Duration.ofMinutes(30)), "TIMEOUT");
		OutboxJob j3 = job(ta2, "CHARGE", "PENDING", 0, now.minus(Duration.ofMinutes(5)), null);
		OutboxJob j4 = job(ta2, "VERIFY", "DONE", 1, now.minusSeconds(900), null);
		OutboxJob j5 = job(ta1, "CHARGE", "DEAD", 8, now.minusSeconds(1000), "Gateway call failed");
		OutboxJob j6 = job(ta2, "INITIATE_LINK", "PROCESSING", 0, now.minusSeconds(60), null);
		OutboxJob j7 = job(tb1, "VERIFY", "SKIPPED", 0, now.minusSeconds(500), null);
		OutboxJob j8 = job(ta1, "VERIFY", "DEAD", 1, now.minusSeconds(400), "Concurrent modification");
		OutboxJob j9 = job(ta1, "INITIATE_LINK", "DEAD", 1, now.minusSeconds(300), null);
		return new Data(alpha, beta, ta1, ta2, tb1, j1, j2, j3, j4, j5, j6, j7, j8, j9);
	}

	/** A job in the given state (the payload carries a sentinel that must never come back). */
	private OutboxJob job(Transaction t, String type, String status, int attempts, Instant nextAttemptAt, String lastError) {
		OutboxJob job = outbox.enqueue(type, t.getId(), Map.of("note", SENTINEL));
		jdbc.update("update outbox_jobs set status = ?, attempts = ?, next_attempt_at = ?, last_error = ?, locked_at = ? "
				+ "where id = ?", status, attempts, Timestamp.from(nextAttemptAt), lastError,
				"PROCESSING".equals(status) ? Timestamp.from(Instant.now()) : null, job.getId());
		em.flush();
		em.clear();
		return jobs.findById(job.getId()).orElseThrow();
	}

	private ResultActions call(String path) throws Exception {
		return mvc.perform(get(path).header("Authorization", admin.bearer()));
	}

	private String body(String path) throws Exception {
		return call(path).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	private ResultActions act(OutboxJob job, String action) throws Exception {
		return mvc.perform(post(OPS + "/jobs/" + job.getPublicId() + "/" + action).header("Authorization", admin.bearer()));
	}

	private void assertProblem(ResultActions r, int status, String detail) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.detail").value(detail));
	}

	private void assertBadRequest(String path) throws Exception {
		call(path).andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
	}

	private Map<String, Object> row(OutboxJob job) {
		return jdbc.queryForMap("select status, attempts, next_attempt_at, last_error, locked_at from outbox_jobs where id = ?",
				job.getId());
	}

	/** H2 returns an OffsetDateTime for a timestamptz column and the PostgreSQL driver a Timestamp. */
	private static Instant instant(Object value) {
		return value instanceof java.time.OffsetDateTime odt ? odt.toInstant() : ((Timestamp) value).toInstant();
	}

	private List<Map<String, Object>> audit() {
		return jdbc.queryForList("select platform_user_id, action, target_type, target_public_id, result_code from "
				+ "admin_audit_log order by id");
	}

	private List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	private int count(JsonNode summary, String type, String status) {
		for (JsonNode t : summary.get("types")) {
			if (t.get("type").asString().equals(type)) {
				return t.get("counts").get(status).asInt();
			}
		}
		return 0;
	}

	// ---------------- summary ----------------

	@Test
	void summaryCountsByTypeAndStatusWithTheOldestDueAgeAndTheDeadCount() throws Exception {
		JsonNode before = json.readTree(body(OPS + "/summary"));
		Data d = seed();
		JsonNode after = json.readTree(body(OPS + "/summary"));

		assertThat(names(after)).containsExactlyInAnyOrder("generatedAt", "deadCount", "types");
		assertThat(after.get("deadCount").asInt() - before.get("deadCount").asInt()).as("j1, j5, j8, j9").isEqualTo(4);
		assertThat(count(after, "WEBHOOK", "DEAD") - count(before, "WEBHOOK", "DEAD")).isEqualTo(1);
		assertThat(count(after, "WEBHOOK", "PENDING") - count(before, "WEBHOOK", "PENDING")).isEqualTo(1);
		assertThat(count(after, "CHARGE", "PENDING") - count(before, "CHARGE", "PENDING")).isEqualTo(1);
		assertThat(count(after, "CHARGE", "DEAD") - count(before, "CHARGE", "DEAD")).isEqualTo(1);
		assertThat(count(after, "VERIFY", "DONE") - count(before, "VERIFY", "DONE")).isEqualTo(1);
		assertThat(count(after, "VERIFY", "SKIPPED") - count(before, "VERIFY", "SKIPPED")).isEqualTo(1);
		assertThat(count(after, "VERIFY", "DEAD") - count(before, "VERIFY", "DEAD")).isEqualTo(1);
		assertThat(count(after, "INITIATE_LINK", "PROCESSING") - count(before, "INITIATE_LINK", "PROCESSING")).isEqualTo(1);
		assertThat(count(after, "INITIATE_LINK", "DEAD") - count(before, "INITIATE_LINK", "DEAD")).isEqualTo(1);
		// Every known type and every status is always present, with zeros.
		List<String> types = new ArrayList<>();
		after.get("types").forEach(t -> types.add(t.get("type").asString()));
		assertThat(types).contains("CHARGE", "VERIFY", "INITIATE_LINK", "WEBHOOK");
		for (JsonNode t : after.get("types")) {
			assertThat(names(t)).containsExactlyInAnyOrder("type", "counts", "oldestDueAgeSeconds");
			assertThat(names(t.get("counts"))).containsExactlyInAnyOrder("PENDING", "PROCESSING", "DONE", "SKIPPED", "DEAD");
		}
		// Oldest DUE age: only PENDING jobs whose next attempt is already due count (j2 for WEBHOOK, j3 for CHARGE).
		long webhookAge = oldestDueAge(after, "WEBHOOK");
		long chargeAge = oldestDueAge(after, "CHARGE");
		assertThat(webhookAge).isGreaterThanOrEqualTo(30 * 60).isLessThan(40 * 60);
		assertThat(chargeAge).isGreaterThanOrEqualTo(5 * 60).isLessThan(15 * 60);
		assertThat(after.toString()).doesNotContain(SENTINEL).doesNotContain(d.alpha().tenant().getSlug());
	}

	private long oldestDueAge(JsonNode summary, String type) {
		for (JsonNode t : summary.get("types")) {
			if (t.get("type").asString().equals(type)) {
				return t.get("oldestDueAgeSeconds").asLong();
			}
		}
		throw new AssertionError(type);
	}

	// ---------------- list ----------------

	@Test
	void theListCarriesTheJobTheTransactionAndTheTenantButNoPayloadOrInternalIds() throws Exception {
		Data d = seed();
		String text = body(OPS + "/jobs?transactionPublicId=" + d.ta1().getPublicId());
		JsonNode page = json.readTree(text);
		assertThat(names(page)).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
		assertThat(page.get("totalElements").asInt()).isEqualTo(4);
		JsonNode first = page.get("content").get(0);
		assertThat(names(first)).containsExactlyInAnyOrderElementsOf(JOB_FIELDS);
		JsonNode webhook = null;
		for (JsonNode item : page.get("content")) {
			if (item.get("publicId").asString().equals(d.j1().getPublicId().toString())) {
				webhook = item;
			}
		}
		assertThat(webhook).isNotNull();
		assertThat(webhook.get("type").asString()).isEqualTo("WEBHOOK");
		assertThat(webhook.get("status").asString()).isEqualTo("DEAD");
		assertThat(webhook.get("attempts").asInt()).isEqualTo(8);
		assertThat(webhook.get("maxAttempts").asInt()).isEqualTo(8);
		assertThat(webhook.get("lastError").asString()).isEqualTo("HTTP_503");
		assertThat(webhook.get("transactionPublicId").asString()).isEqualTo(d.ta1().getPublicId().toString());
		assertThat(webhook.get("tenantPublicId").asString()).isEqualTo(d.alpha().tenant().getPublicId().toString());
		assertThat(webhook.get("tenantName").asString()).isEqualTo("Alpha Co");
		assertThat(webhook.get("tenantSlug").asString()).isEqualTo(d.alpha().tenant().getSlug());
		assertThat(text).doesNotContain(SENTINEL).doesNotContain("payload").doesNotContain("aggregate")
				.doesNotContain("\"id\"").doesNotContain("\"version\"");
		assertThat(text).doesNotContain("\"" + d.j1().getId() + "\"").doesNotContain("\"transactionId\"");
	}

	@Test
	void listFiltersCombineAndSortAndPaginate() throws Exception {
		Data d = seed();
		String mine = "&transactionPublicId=";
		assertThat(publicIds(OPS + "/jobs?type=WEBHOOK" + mine + d.ta1().getPublicId())).containsExactly(d.j1().getPublicId());
		assertThat(publicIds(OPS + "/jobs?status=DEAD" + mine + d.ta1().getPublicId())).containsExactlyInAnyOrder(
				d.j1().getPublicId(), d.j5().getPublicId(), d.j8().getPublicId(), d.j9().getPublicId());
		assertThat(publicIds(OPS + "/jobs?status=DEAD&type=VERIFY" + mine + d.ta1().getPublicId()))
				.containsExactly(d.j8().getPublicId());
		assertThat(publicIds(OPS + "/jobs?type=CHARGE&status=PENDING&size=100")).contains(d.j3().getPublicId())
				.doesNotContain(d.j5().getPublicId());
		// olderThan: the next attempt was due at least that many minutes ago (j2: 30 min, j3: 5 min, j1: 2 hours).
		List<UUID> older20 = publicIds(OPS + "/jobs?olderThan=20&status=PENDING&size=100");
		assertThat(older20).contains(d.j2().getPublicId()).doesNotContain(d.j3().getPublicId());
		List<UUID> older3 = publicIds(OPS + "/jobs?olderThan=3&status=PENDING&size=100");
		assertThat(older3).contains(d.j2().getPublicId(), d.j3().getPublicId());
		assertThat(publicIds(OPS + "/jobs?olderThan=90&transactionPublicId=" + d.ta1().getPublicId()))
				.containsExactly(d.j1().getPublicId());
		// Another tenant's transaction and an unknown one.
		assertThat(publicIds(OPS + "/jobs?transactionPublicId=" + d.tb1().getPublicId())).containsExactlyInAnyOrder(
				d.j2().getPublicId(), d.j7().getPublicId());
		assertThat(publicIds(OPS + "/jobs?transactionPublicId=" + UUID.randomUUID())).isEmpty();
		// Sorting and paging.
		JsonNode asc = json.readTree(body(OPS + "/jobs?sort=attempts,asc&size=2" + mine + d.ta1().getPublicId()));
		assertThat(asc.get("content").size()).isEqualTo(2);
		assertThat(asc.get("totalElements").asInt()).isEqualTo(4);
		assertThat(asc.get("totalPages").asInt()).isEqualTo(2);
		assertThat(asc.get("content").get(0).get("attempts").asInt()).isLessThanOrEqualTo(asc.get("content").get(1).get("attempts").asInt());
		JsonNode page2 = json.readTree(body(OPS + "/jobs?sort=createdAt,desc&page=1&size=3" + mine + d.ta1().getPublicId()));
		assertThat(page2.get("content").size()).isEqualTo(1);
		for (String sort : List.of("createdAt", "updatedAt", "nextAttemptAt", "attempts", "status", "type")) {
			call(OPS + "/jobs?size=5&sort=" + sort + ",desc").andExpect(status().isOk());
		}
	}

	@Test
	void invalidListInputIsA400() throws Exception {
		seed();
		assertBadRequest(OPS + "/jobs?type=UNKNOWN");
		assertBadRequest(OPS + "/jobs?type=webhook");
		assertBadRequest(OPS + "/jobs?status=BOGUS");
		assertBadRequest(OPS + "/jobs?olderThan=0");
		assertBadRequest(OPS + "/jobs?olderThan=-5");
		assertBadRequest(OPS + "/jobs?olderThan=abc");
		assertBadRequest(OPS + "/jobs?transactionPublicId=not-a-uuid");
		assertBadRequest(OPS + "/jobs?page=-1");
		assertBadRequest(OPS + "/jobs?size=0");
		assertBadRequest(OPS + "/jobs?size=101");
		assertBadRequest(OPS + "/jobs?sort=payload");
		assertBadRequest(OPS + "/jobs?sort=id");
		assertBadRequest(OPS + "/jobs?sort=attempts,sideways");
		assertBadRequest(OPS + "/jobs?sort=attempts;drop");
	}

	private List<UUID> publicIds(String path) throws Exception {
		List<UUID> ids = new ArrayList<>();
		json.readTree(body(path)).get("content").forEach(i -> ids.add(UUID.fromString(i.get("publicId").asString())));
		return ids;
	}

	// ---------------- detail ----------------

	@Test
	void detailShowsTheJobWithItsTransactionAndTenantAndNothingElse() throws Exception {
		Data d = seed();
		String text = body(OPS + "/jobs/" + d.j2().getPublicId());
		JsonNode job = json.readTree(text);
		assertThat(names(job)).containsExactlyInAnyOrderElementsOf(JOB_FIELDS);
		assertThat(job.get("publicId").asString()).isEqualTo(d.j2().getPublicId().toString());
		assertThat(job.get("type").asString()).isEqualTo("WEBHOOK");
		assertThat(job.get("status").asString()).isEqualTo("PENDING");
		assertThat(job.get("attempts").asInt()).isEqualTo(2);
		assertThat(job.get("lastError").asString()).isEqualTo("TIMEOUT");
		assertThat(job.get("lockedAt").isNull()).isTrue();
		assertThat(job.get("deadlineAt").isNull()).isTrue();
		assertThat(job.get("transactionPublicId").asString()).isEqualTo(d.tb1().getPublicId().toString());
		assertThat(job.get("tenantName").asString()).isEqualTo("Beta Co");
		assertThat(Instant.parse(job.get("nextAttemptAt").asString())).isBefore(Instant.now());
		JsonNode processing = json.readTree(body(OPS + "/jobs/" + d.j6().getPublicId()));
		assertThat(processing.get("lockedAt").isNull()).isFalse();
		assertThat(text).doesNotContain(SENTINEL).doesNotContain("payload");
		assertProblem(call(OPS + "/jobs/" + UUID.randomUUID()), 404, "Outbox job not found.");
		assertBadRequest(OPS + "/jobs/not-a-uuid");
	}

	// ---------------- statement counts ----------------

	private long statements(String path) throws Exception {
		String auth = admin.bearer();
		mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isOk());
		var stats = statistics();
		em.flush();
		em.clear();
		stats.clear();
		mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isOk());
		return stats.getPrepareStatementCount();
	}

	@Test
	void statementCountsDoNotDependOnTheNumberOfJobsTenantsOrTransactions() throws Exception {
		Data d = seed();
		String detail = OPS + "/jobs/" + d.j1().getPublicId();
		String filtered = OPS + "/jobs?size=100&type=WEBHOOK&status=DEAD&olderThan=1&transactionPublicId=" + d.ta1().getPublicId();
		long summary2 = statements(OPS + "/summary");
		long list2 = statements(OPS + "/jobs?size=100");
		long filtered2 = statements(filtered);
		long detail2 = statements(detail);
		int rows2 = json.readTree(body(OPS + "/jobs?size=100")).get("content").size();
		for (int i = 0; i < 15; i++) {
			Merchant m = namedMerchant("Bulk " + i);
			Transaction t = seedTransaction(m, "bulk-" + i, "1.00", TransactionStatus.APPROVED, Instant.now().minusSeconds(100 + i));
			job(t, "WEBHOOK", "DEAD", 8, Instant.now().minusSeconds(600), "HTTP_500");
			job(t, "CHARGE", "PENDING", 0, Instant.now().minusSeconds(900), null);
		}
		long summary20 = statements(OPS + "/summary");
		long list20 = statements(OPS + "/jobs?size=100");
		long filtered20 = statements(filtered);
		long detail20 = statements(detail);
		int rows20 = json.readTree(body(OPS + "/jobs?size=100")).get("content").size();
		assertThat(rows20).isEqualTo(rows2 + 30);
		assertThat(summary20).as("summary statements").isEqualTo(summary2);
		assertThat(list20).as("list statements").isEqualTo(list2);
		assertThat(filtered20).as("filtered list statements").isEqualTo(filtered2);
		assertThat(detail20).as("detail statements").isEqualTo(detail2);
	}

	// ---------------- retry ----------------

	@Test
	void retryingADeadJobMakesItPendingAgainWithAFreshBudgetAndAnAuditRow() throws Exception {
		Data d = seed();
		act(d.j1(), "retry").andExpect(status().isOk()).andExpect(jsonPath("$.publicId").value(d.j1().getPublicId().toString()))
				.andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.attempts").value(0))
				.andExpect(jsonPath("$.lastError").doesNotExist()).andExpect(jsonPath("$.tenantName").value("Alpha Co"));
		Map<String, Object> row = row(d.j1());
		assertThat(row.get("status")).isEqualTo("PENDING");
		assertThat(((Number) row.get("attempts")).intValue()).isZero();
		assertThat(row.get("last_error")).isNull();
		assertThat(row.get("locked_at")).isNull();
		assertThat(instant(row.get("next_attempt_at"))).isBetween(Instant.now().minusSeconds(60),
				Instant.now().plusSeconds(5));
		assertThat(jdbc.queryForObject("select max_attempts from outbox_jobs where id = ?", Integer.class, d.j1().getId()))
				.isEqualTo(8);
		List<Map<String, Object>> rows = audit();
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0)).containsEntry("action", "OUTBOX_RETRY").containsEntry("target_type", "OUTBOX_JOB")
				.containsEntry("result_code", "OK").containsEntry("target_public_id", d.j1().getPublicId())
				.containsEntry("platform_user_id", admin.seeded().getId());
	}

	@Test
	void retryingAPendingJobBringsItsNextAttemptForwardAndResetsItsAttempts() throws Exception {
		Instant later = Instant.now().plus(Duration.ofHours(2));
		Data d = seed();
		jdbc.update("update outbox_jobs set next_attempt_at = ?, attempts = 5, last_error = 'HTTP_500' where id = ?",
				Timestamp.from(later), d.j2().getId());
		em.clear();

		act(d.j2(), "retry").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.attempts").value(0));

		Map<String, Object> row = row(d.j2());
		assertThat(instant(row.get("next_attempt_at"))).isBefore(Instant.now().plusSeconds(5));
		assertThat(row.get("last_error")).isNull();
		assertThat(audit()).hasSize(1);
	}

	@Test
	void retryOfAnyOtherStateIs409AndChangesNothing() throws Exception {
		Data d = seed();
		for (OutboxJob job : List.of(d.j4(), d.j6(), d.j7())) {
			Map<String, Object> before = row(job);
			assertProblem(act(job, "retry"), 409, ONLY_PENDING_OR_DEAD_RETRY);
			assertThat(row(job)).isEqualTo(before);
		}
		assertThat(audit()).extracting(r -> r.get("action")).containsOnly("OUTBOX_RETRY");
		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("JOB_DONE", "JOB_PROCESSING", "JOB_SKIPPED");
	}

	@Test
	void retryIsRefusedForChargeVerifyAndLinkJobsWhoseTransactionIsAlreadyFinalEvenWhenDead() throws Exception {
		Data d = seed();
		for (OutboxJob job : List.of(d.j5(), d.j8(), d.j9())) {
			Map<String, Object> before = row(job);
			assertProblem(act(job, "retry"), 409, TRANSACTION_IS_FINAL);
			assertThat(row(job)).isEqualTo(before);
		}
		assertThat(audit()).hasSize(3).allSatisfy(r -> assertThat(r).containsEntry("result_code", "TRANSACTION_FINAL"));
		// A PENDING job of a transaction that is NOT final may be retried; and the webhook of a final transaction may be.
		act(d.j3(), "retry").andExpect(status().isOk());
		act(d.j1(), "retry").andExpect(status().isOk());
		assertThat(audit()).hasSize(5);
	}

	@Test
	void retryOfAnUnknownJobIs404AndLeavesNoAuditRow() throws Exception {
		seed();
		assertProblem(mvc.perform(post(OPS + "/jobs/" + UUID.randomUUID() + "/retry").header("Authorization", admin.bearer())),
				404, "Outbox job not found.");
		assertProblem(mvc.perform(post(OPS + "/jobs/" + UUID.randomUUID() + "/cancel").header("Authorization", admin.bearer())),
				404, "Outbox job not found.");
		mvc.perform(post(OPS + "/jobs/not-a-uuid/retry").header("Authorization", admin.bearer()))
				.andExpect(status().isBadRequest());
		assertThat(audit()).isEmpty();
	}

	// ---------------- cancel ----------------

	@Test
	void cancelingAPendingOrDeadJobSkipsItAndWritesAnAuditRow() throws Exception {
		Data d = seed();
		act(d.j3(), "cancel").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SKIPPED"));
		act(d.j1(), "cancel").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SKIPPED"));
		assertThat(row(d.j3()).get("status")).isEqualTo("SKIPPED");
		assertThat(row(d.j1()).get("status")).isEqualTo("SKIPPED");
		assertThat(audit()).hasSize(2).allSatisfy(r -> assertThat(r).containsEntry("action", "OUTBOX_CANCEL")
				.containsEntry("target_type", "OUTBOX_JOB").containsEntry("result_code", "OK"));
		assertThat(audit().get(0)).containsEntry("target_public_id", d.j3().getPublicId());
		assertThat(audit().get(1)).containsEntry("target_public_id", d.j1().getPublicId());
		// A canceled job is terminal: neither retry nor cancel apply any more.
		assertProblem(act(d.j3(), "cancel"), 409, ONLY_PENDING_OR_DEAD_CANCEL);
		assertProblem(act(d.j3(), "retry"), 409, ONLY_PENDING_OR_DEAD_RETRY);
	}

	@Test
	void cancelOfDoneProcessingOrSkippedJobsIs409AndChangesNothing() throws Exception {
		Data d = seed();
		for (OutboxJob job : List.of(d.j4(), d.j6(), d.j7())) {
			Map<String, Object> before = row(job);
			assertProblem(act(job, "cancel"), 409, ONLY_PENDING_OR_DEAD_CANCEL);
			assertThat(row(job)).isEqualTo(before);
		}
		assertThat(audit()).extracting(r -> r.get("action")).containsOnly("OUTBOX_CANCEL");
		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("JOB_DONE", "JOB_PROCESSING", "JOB_SKIPPED");
	}

	// ---------------- audit list ----------------

	@Test
	void theAuditListShowsActionsNewestFirstWithTheActorAsPublicIdAndNameOnly() throws Exception {
		Data d = seed();
		act(d.j1(), "retry").andExpect(status().isOk());
		act(d.j3(), "cancel").andExpect(status().isOk());
		act(d.j4(), "retry").andExpect(status().isConflict());

		String text = body(AUDIT);
		JsonNode page = json.readTree(text);
		assertThat(names(page)).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
		assertThat(page.get("totalElements").asInt()).isEqualTo(3);
		JsonNode newest = page.get("content").get(0);
		assertThat(names(newest)).containsExactlyInAnyOrder("action", "targetType", "targetPublicId", "resultCode", "occurredAt",
				"actor");
		assertThat(newest.get("action").asString()).isEqualTo("OUTBOX_RETRY");
		assertThat(newest.get("resultCode").asString()).isEqualTo("JOB_DONE");
		assertThat(newest.get("targetType").asString()).isEqualTo("OUTBOX_JOB");
		assertThat(newest.get("targetPublicId").asString()).isEqualTo(d.j4().getPublicId().toString());
		assertThat(names(newest.get("actor"))).containsExactlyInAnyOrder("publicId", "name");
		assertThat(newest.get("actor").get("publicId").asString()).isEqualTo(admin.seeded().getPublicId().toString());
		assertThat(newest.get("actor").get("name").asString()).isEqualTo("Seeded Admin");
		assertThat(text).doesNotContain("@").doesNotContain("passwordHash").doesNotContain("\"id\"");

		assertThat(auditActions(AUDIT + "?action=OUTBOX_CANCEL")).containsExactly("OUTBOX_CANCEL");
		assertThat(auditActions(AUDIT + "?action=OUTBOX_RETRY")).containsExactly("OUTBOX_RETRY", "OUTBOX_RETRY");
		assertThat(auditActions(AUDIT + "?action=WEBHOOK_REDELIVER")).isEmpty();
		assertThat(auditActions(AUDIT + "?platformUserPublicId=" + admin.seeded().getPublicId())).hasSize(3);
		assertThat(auditActions(AUDIT + "?occurredFrom=" + Instant.now().minusSeconds(600) + "&occurredTo="
				+ Instant.now().plusSeconds(600))).hasSize(3);
		assertThat(auditActions(AUDIT + "?occurredFrom=" + Instant.now().plusSeconds(600))).isEmpty();
		assertThat(auditActions(AUDIT + "?occurredTo=" + Instant.now().minusSeconds(600))).isEmpty();
		assertThat(auditActions(AUDIT + "?sort=occurredAt,asc&size=1")).containsExactly("OUTBOX_RETRY");
		JsonNode paged = json.readTree(body(AUDIT + "?size=2&page=1"));
		assertThat(paged.get("content").size()).isEqualTo(1);
		assertThat(paged.get("totalPages").asInt()).isEqualTo(2);
	}

	@Test
	void theAuditListRejectsBadInputAndAnUnknownPlatformUser() throws Exception {
		seed();
		assertBadRequest(AUDIT + "?action=DROP_TABLE");
		assertBadRequest(AUDIT + "?resultCode=NOPE");
		assertBadRequest(AUDIT + "?resultCode=ok");
		assertBadRequest(AUDIT + "?platformUserPublicId=not-a-uuid");
		assertBadRequest(AUDIT + "?occurredFrom=yesterday");
		assertBadRequest(AUDIT + "?page=-1");
		assertBadRequest(AUDIT + "?size=101");
		assertBadRequest(AUDIT + "?sort=platformUserId");
		assertBadRequest(AUDIT + "?sort=occurredAt,up");
		call(AUDIT + "?platformUserPublicId=" + UUID.randomUUID()).andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void theAuditListFiltersByResultCodeOldAndNewAndCombinesItWithTheOtherFilters() throws Exception {
		Data d = seed();
		act(d.j1(), "retry").andExpect(status().isOk());
		act(d.j3(), "cancel").andExpect(status().isOk());
		act(d.j4(), "retry").andExpect(status().isConflict());
		act(d.j6(), "cancel").andExpect(status().isConflict());
		// A row written before V33 keeps the generic code.
		jdbc.update("insert into admin_audit_log (platform_user_id, action, target_type, target_public_id, result_code, "
				+ "occurred_at) values (?, 'OUTBOX_RETRY', 'OUTBOX_JOB', ?, 'STATE_NOT_ALLOWED', ?)",
				admin.seeded().getId(), UUID.randomUUID(), java.sql.Timestamp.from(Instant.now()));

		assertThat(auditActions(AUDIT + "?resultCode=OK")).containsExactlyInAnyOrder("OUTBOX_RETRY", "OUTBOX_CANCEL");
		assertThat(auditActions(AUDIT + "?resultCode=JOB_DONE")).containsExactly("OUTBOX_RETRY");
		assertThat(auditActions(AUDIT + "?resultCode=JOB_PROCESSING")).containsExactly("OUTBOX_CANCEL");
		assertThat(auditActions(AUDIT + "?resultCode=STATE_NOT_ALLOWED")).containsExactly("OUTBOX_RETRY");
		assertThat(auditActions(AUDIT + "?resultCode=RATE_LIMITED")).isEmpty();
		assertThat(auditActions(AUDIT + "?resultCode=OK&action=OUTBOX_CANCEL")).containsExactly("OUTBOX_CANCEL");
		assertThat(auditActions(AUDIT + "?resultCode=JOB_DONE&action=OUTBOX_CANCEL")).isEmpty();
		assertThat(auditActions(AUDIT + "?resultCode=OK&platformUserPublicId=" + admin.seeded().getPublicId())).hasSize(2);
		assertThat(auditActions(AUDIT + "?resultCode=OK&occurredFrom=" + Instant.now().plusSeconds(600))).isEmpty();
		JsonNode page = json.readTree(body(AUDIT + "?resultCode=OK&size=1"));
		assertThat(page.get("totalElements").asInt()).isEqualTo(2);
		assertThat(page.get("content").get(0).get("resultCode").asString()).isEqualTo("OK");
	}

	private List<String> auditActions(String path) throws Exception {
		List<String> actions = new ArrayList<>();
		json.readTree(body(path)).get("content").forEach(i -> actions.add(i.get("action").asString()));
		return actions;
	}

	// ---------------- immutability ----------------

	@Test
	void theAuditTrailOffersNoUpdateOrDeleteAndAnEntityChangeNeverReachesTheRow() throws Exception {
		for (Method m : AdminAuditLogRepository.class.getMethods()) {
			String name = m.getName().toLowerCase();
			assertThat(name).as("repository method " + m).doesNotStartWith("delete").doesNotStartWith("remove")
					.doesNotStartWith("update").doesNotStartWith("set").doesNotContain("flush");
			assertThat(m.isAnnotationPresent(org.springframework.data.jpa.repository.Modifying.class)).as(m.toString()).isFalse();
		}
		assertThat(org.springframework.data.repository.CrudRepository.class.isAssignableFrom(AdminAuditLogRepository.class))
				.as("no inherited delete methods").isFalse();
		for (Method m : AdminAuditLog.class.getMethods()) {
			assertThat(m.getName()).as("entity method " + m).doesNotStartWith("set").doesNotStartWith("update");
		}
		assertThat(AdminAuditLog.class.isAnnotationPresent(org.hibernate.annotations.Immutable.class)).isTrue();

		Data d = seed();
		act(d.j1(), "cancel").andExpect(status().isOk());
		em.flush();
		em.clear();
		AdminAuditLog entity = auditLog.findAll().get(0);
		ReflectionTestUtils.setField(entity, "occurredAt", Instant.parse("2001-01-01T00:00:00Z"));
		ReflectionTestUtils.setField(entity, "action", com.kodicia.billing.ops.AdminAction.OUTBOX_RETRY);
		em.flush();
		em.clear();
		Map<String, Object> stored = jdbc.queryForMap("select action, occurred_at from admin_audit_log");
		assertThat(stored.get("action")).isEqualTo("OUTBOX_CANCEL");
		assertThat(instant(stored.get("occurred_at"))).isAfter(Instant.parse("2020-01-01T00:00:00Z"));
	}

	// ---------------- access ----------------

	private static List<MockHttpServletRequestBuilder> everyEndpoint() {
		UUID id = UUID.randomUUID();
		return List.of(get(OPS + "/summary"), get(OPS + "/jobs"), get(OPS + "/jobs/" + id),
				post(OPS + "/jobs/" + id + "/retry"), post(OPS + "/jobs/" + id + "/cancel"), get(AUDIT));
	}

	@Test
	void aPlatformTokenReachesEveryEndpoint() throws Exception {
		Data d = seed();
		String bearer = admin.bearer();
		mvc.perform(get(OPS + "/summary").header("Authorization", bearer)).andExpect(status().isOk());
		mvc.perform(get(OPS + "/jobs").header("Authorization", bearer)).andExpect(status().isOk());
		mvc.perform(get(OPS + "/jobs/" + d.j1().getPublicId()).header("Authorization", bearer)).andExpect(status().isOk());
		mvc.perform(get(AUDIT).header("Authorization", bearer)).andExpect(status().isOk());
	}

	@Test
	void withoutATokenEveryEndpointAndMethodIs401() throws Exception {
		UUID id = UUID.randomUUID();
		for (String path : List.of(OPS + "/summary", OPS + "/jobs", OPS + "/jobs/" + id, OPS + "/jobs/" + id + "/retry",
				OPS + "/jobs/" + id + "/cancel", AUDIT)) {
			for (MockHttpServletRequestBuilder req : List.of(get(path), post(path), put(path), patch(path), delete(path))) {
				mvc.perform(req).andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"))
						.andExpect(jsonPath("$.detail").value("Missing or invalid access token."));
			}
		}
	}

	@Test
	void aTenantTokenIs403OnEveryEndpoint() throws Exception {
		String tenant = admin.tenantToken();
		for (MockHttpServletRequestBuilder req : everyEndpoint()) {
			mvc.perform(req.header("Authorization", "Bearer " + tenant)).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.detail").value("This endpoint requires a platform access token."));
		}
	}

	@Test
	void anApiKeyIsNotAnAdminCredentialAndAnActionWithoutATokenChangesNothing() throws Exception {
		Data d = seed();
		mvc.perform(post(OPS + "/jobs/" + d.j1().getPublicId() + "/retry").header("X-API-Key", d.alpha().apiKey()))
				.andExpect(status().isUnauthorized());
		mvc.perform(post(OPS + "/jobs/" + d.j1().getPublicId() + "/cancel")).andExpect(status().isUnauthorized());
		assertThat(row(d.j1()).get("status")).isEqualTo("DEAD");
		assertThat(audit()).isEmpty();
	}

	@Test
	void lookAlikePrefixesFailClosed() throws Exception {
		UUID id = UUID.randomUUID();
		for (String prefix : List.of("/api/v1/admin-not", "/api/v1/administrator", "/api/v1/admins", "/api/v1/admin-ops")) {
			for (String tail : List.of("/ops/outbox/summary", "/ops/outbox/jobs", "/ops/outbox/jobs/" + id + "/retry",
					"/ops/audit")) {
				mvc.perform(get(prefix + tail)).andExpect(status().isUnauthorized());
				mvc.perform(post(prefix + tail)).andExpect(status().isUnauthorized());
			}
		}
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).contains("/api/v1/admin");
	}
}
