package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** {@code GET /api/v1/checkout/session/result}: how the widget learns the payment outcome after paying. */
public class CheckoutResultApiTest extends TransactionsTestSupport {

	static final String RESULT = "/api/v1/checkout/session/result";
	static final String SESSION = "/api/v1/checkout/session";
	static final String PAY = SESSION + "/pay";
	static final String SHOP = "https://shop.example.com";

	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	OutboxWorker worker;
	@jakarta.persistence.PersistenceContext
	jakarta.persistence.EntityManager entityManager;

	private final ObjectMapper json = new ObjectMapper();

	@BeforeEach
	void reset() {
		adapter.reset();
	}

	private ResultActions result(String token) throws Exception {
		return mvc.perform(get(RESULT).headers(widgetHeaders(token)));
	}

	private ResultActions pay(String token) throws Exception {
		return mvc.perform(post(PAY).headers(widgetHeaders(token)));
	}

	private void runWorker() {
		worker.runOnce();
		transactions.flush();
	}

	private void setCompletedAt(Seeded s, Instant at) {
		entityManager.flush();
		jdbc.update("update checkout_sessions set completed_at = ? where id = ?",
				at == null ? null : Timestamp.from(at), s.session().getId());
		entityManager.clear();
	}

	private void setStatus(Seeded s, String status) {
		entityManager.flush();
		jdbc.update("update checkout_sessions set status = ? where id = ?", status, s.session().getId());
		entityManager.clear();
	}

	private JsonNode body(ResultActions r) throws Exception {
		return json.readTree(r.andReturn().getResponse().getContentAsString());
	}

	private List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	private void allowOrigin(Merchant m, String origin) {
		var settings = com.kodicia.billing.configurations.domain.TenantSettings.create(m.tenant().getId());
		settings.replace(null, null, List.of(origin));
		settingsRepository.saveAndFlush(settings);
	}

	// ---- outcome by state ----

	@Test
	void beforePayTheSessionIsOpenWithNoPayment() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		ResultActions r = result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.sessionStatus").value("OPEN"))
				.andExpect(jsonPath("$.paymentStatus").value((Object) null))
				.andExpect(jsonPath("$.completedAt").value((Object) null));
		assertThat(fieldNames(body(r))).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt");
	}

	@Test
	void afterPayItIsCompletedAndPendingWithACompletedAt() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		Instant before = Instant.now().minusSeconds(2);
		pay(s.token()).andExpect(status().isOk());
		Instant after = Instant.now().plusSeconds(2);

		ResultActions r = result(s.token()).andExpect(status().isOk())
				.andExpect(jsonPath("$.sessionStatus").value("COMPLETED"))
				.andExpect(jsonPath("$.paymentStatus").value("PENDING"));
		Instant completedAt = Instant.parse(body(r).get("completedAt").asString());
		assertThat(completedAt).isBetween(before, after);
		assertThat(sessions.findById(s.session().getId()).orElseThrow().getCompletedAt()).isNotNull();
	}

	@Test
	void reflectsApprovedAfterTheWorkerRuns() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		adapter.behaviour = r -> ChargeResult.approved("gw-1");
		pay(s.token()).andExpect(status().isOk());
		runWorker();
		result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.sessionStatus").value("COMPLETED"))
				.andExpect(jsonPath("$.paymentStatus").value("APPROVED"));
	}

	@Test
	void reflectsDeclinedAndFailedAfterTheWorkerRuns() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded declined = seedOpenSession(m, "5.00");
		adapter.behaviour = r -> ChargeResult.declined("d-1");
		pay(declined.token()).andExpect(status().isOk());
		runWorker();
		Seeded failed = seedOpenSession(m, "5.00");
		adapter.behaviour = r -> ChargeResult.failed(null);
		pay(failed.token()).andExpect(status().isOk());
		runWorker();

		result(declined.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("DECLINED"));
		result(failed.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("FAILED"));
	}

	@Test
	void polledResultsAreIdempotentAndDoNotChangeAnything() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());
		long transactionsBefore = transactions.count();
		for (int i = 0; i < 3; i++) {
			result(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("PENDING"));
		}
		assertThat(transactions.count()).isEqualTo(transactionsBefore);
		assertThat(adapter.calls).isEmpty();
	}

	// ---- window ----

	@Test
	void worksInsideTheWindowAndIs410AfterIt() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());

		setCompletedAt(s, Instant.now().minus(29, ChronoUnit.MINUTES));
		result(s.token()).andExpect(status().isOk());

		setCompletedAt(s, Instant.now().minus(31, ChronoUnit.MINUTES));
		result(s.token()).andExpect(status().isGone());
	}

	@Test
	void completedRowWithoutCompletedAtIsPastTheWindow() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());
		setCompletedAt(s, null);
		result(s.token()).andExpect(status().isGone());
	}

	@Test
	void expiredOpenSessionIs410() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedSession(m, "15.00", Instant.now().minusSeconds(5));
		result(s.token()).andExpect(status().isGone());
	}

	@Test
	void cancelledSessionIs410() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		setStatus(s, "CANCELLED");
		result(s.token()).andExpect(status().isGone());
		// Even with a recent completed_at a cancelled session never reports a result.
		setCompletedAt(s, Instant.now());
		result(s.token()).andExpect(status().isGone());
	}

	@Test
	void goneBodyIsTheFixedProblemWithoutSecrets() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedSession(m, "15.00", Instant.now().minusSeconds(5));
		String body = result(s.token()).andExpect(status().isGone()).andReturn().getResponse().getContentAsString();
		assertThat(body).contains("The checkout session has expired or is no longer open.").doesNotContain(s.token());
	}

	// ---- the other widget endpoints keep today's behavior ----

	@Test
	void completedSessionStillCannotReadDetailsOrPayAgain() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());
		result(s.token()).andExpect(status().isOk());

		mvc.perform(get(SESSION).headers(widgetHeaders(s.token()))).andExpect(status().isGone());
		pay(s.token()).andExpect(status().isGone());
		assertThat(transactions.count()).isEqualTo(1);
	}

	@Test
	void payStillWorksOnAnOpenSessionAfterReadingItsResult() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		result(s.token()).andExpect(status().isOk());
		pay(s.token()).andExpect(status().isOk());
	}

	// ---- authentication and origin ----

	@Test
	void missingOrWrongTokenIs401() throws Exception {
		mvc.perform(get(RESULT)).andExpect(status().isUnauthorized());
		mvc.perform(get(RESULT).headers(widgetHeaders(" "))).andExpect(status().isUnauthorized());
		mvc.perform(get(RESULT).headers(widgetHeaders("chk_unknown"))).andExpect(status().isUnauthorized());
	}

	@Test
	void foreignOriginIs403AndAllowedOriginGetsCorsHeaders() throws Exception {
		Merchant m = merchantWithAdapter();
		allowOrigin(m, SHOP);
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());

		var foreign = mvc.perform(get(RESULT).headers(widgetHeaders(s.token())).header("Origin", "https://evil.example.net"))
				.andExpect(status().isForbidden()).andReturn().getResponse();
		assertThat(foreign.getHeader("Access-Control-Allow-Origin")).isNull();
		assertThat(foreign.getContentAsString()).doesNotContain("PENDING").doesNotContain("sessionStatus");

		var allowed = mvc.perform(get(RESULT).headers(widgetHeaders(s.token())).header("Origin", SHOP))
				.andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("PENDING")).andReturn()
				.getResponse();
		assertThat(allowed.getHeader("Access-Control-Allow-Origin")).isEqualTo(SHOP);
		assertThat(allowed.getHeaders("Vary")).contains("Origin");
	}

	@Test
	void tenantWithoutAllowedOriginsRejectsAnyOriginOnTheResult() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		mvc.perform(get(RESULT).headers(widgetHeaders(s.token())).header("Origin", SHOP))
				.andExpect(status().isForbidden());
	}

	@Test
	void preflightIsAnsweredForTheResultPath() throws Exception {
		mvc.perform(options(RESULT).header("Origin", SHOP).header("Access-Control-Request-Method", "GET"))
				.andExpect(status().isNoContent());
	}

	// ---- the response exposes only the three fields ----

	@Test
	void bodyHasOnlyTheThreeFieldsAndNoInternalData() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		adapter.behaviour = r -> ChargeResult.approved("gw-secret-ref-99");
		pay(s.token()).andExpect(status().isOk());
		runWorker();

		ResultActions r = result(s.token()).andExpect(status().isOk());
		String raw = r.andReturn().getResponse().getContentAsString();
		assertThat(fieldNames(body(r))).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt");
		var tx = transactions.findAll().get(0);
		assertThat(raw).doesNotContain("15.0").doesNotContain("order-1").doesNotContain("gw-secret-ref-99")
				.doesNotContain("A description").doesNotContain("pro").doesNotContain(tx.getPublicId().toString())
				.doesNotContain(s.session().getPublicId().toString()).doesNotContain(s.token())
				.doesNotContain(m.tenant().getPublicId().toString());
	}

	// ---- path-variant and method bypass attempts against a COMPLETED, in-window session ----

	private Seeded completedInWindow() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());
		return s;
	}

	private ResultActions send(MockHttpServletRequestBuilder req, String token) throws Exception {
		return mvc.perform(req.headers(widgetHeaders(token)));
	}

	@Test
	void otherMethodsOnTheResultPathAreRejectedForACompletedSession() throws Exception {
		Seeded s = completedInWindow();
		send(post(RESULT), s.token()).andExpect(status().isGone());
		send(put(RESULT), s.token()).andExpect(status().isGone());
		send(head(RESULT), s.token()).andExpect(status().isGone());
		send(options(RESULT), s.token()).andExpect(status().isGone());
	}

	@Test
	void pathVariantsNeverReachSessionDetailsOrPayForACompletedSession() throws Exception {
		Seeded s = completedInWindow();
		long count = transactions.count();
		String[] variants = { SESSION, SESSION + "/", SESSION + ";x=1", "/API/V1/CHECKOUT/SESSION",
				"/api/v1//checkout/session", "/api/v1/checkout/session/result/../", "/api/v1/checkout/%73ession",
				SESSION + "/result/..", SESSION + "/./", "/api/v1/checkout/session/x/..", SESSION + "/%2e" };
		for (String uri : variants) {
			send(get(java.net.URI.create(uri)), s.token()).andExpect(status().isGone());
		}
		String[] payVariants = { PAY, PAY + "/", PAY + ";x=1", "/API/V1/CHECKOUT/SESSION/PAY",
				"/api/v1//checkout/session/pay", SESSION + "/result/../pay", SESSION + "/%70ay", SESSION + "//pay",
				SESSION + "/pay/../pay" };
		for (String uri : payVariants) {
			send(post(java.net.URI.create(uri)), s.token()).andExpect(status().isGone());
			send(get(java.net.URI.create(uri)), s.token()).andExpect(status().isGone());
		}
		assertThat(transactions.count()).isEqualTo(count);
	}

	@Test
	void resultPathVariantsThatAreNotTheEndpointAreNotServedForACompletedSession() throws Exception {
		Seeded s = completedInWindow();
		for (String uri : new String[] { RESULT + "/", "/API/V1/CHECKOUT/SESSION/RESULT", "/api/v1//checkout/session/result",
				SESSION + "//result", RESULT + "/extra", RESULT + "s", SESSION + "/pay/../result",
				SESSION + "/%2572esult" }) {
			int status = send(get(java.net.URI.create(uri)), s.token()).andReturn().getResponse().getStatus();
			assertThat(status).as(uri).isIn(404, 410, 400);
		}
	}

	@Test
	void resultPathWithPathParametersIsStillTheResultEndpoint() throws Exception {
		Seeded s = completedInWindow();
		send(get(java.net.URI.create(RESULT + ";x=1")), s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.sessionStatus").value("COMPLETED"));
	}

	// ---- domain ----

	@Test
	void completeStampsCompletedAtAndOnlyOnce() {
		Merchant m = merchantWithAdapter();
		CheckoutSession session = seedOpenSession(m, "5.00").session();
		assertThat(session.getCompletedAt()).isNull();
		Instant at = Instant.parse("2026-05-01T12:00:00Z");
		session.complete(at);
		assertThat(session.getStatus()).isEqualTo(CheckoutSessionStatus.COMPLETED);
		assertThat(session.getCompletedAt()).isEqualTo(at);
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> session.complete(at.plusSeconds(1)))
				.isInstanceOf(IllegalStateException.class);
		assertThat(session.getCompletedAt()).isEqualTo(at);
	}
}
