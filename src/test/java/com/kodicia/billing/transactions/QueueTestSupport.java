package com.kodicia.billing.transactions;

import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Shared set-up of the link-creation-queue tests (T28a): the real Payphone adapter talks to the loopback fake server, the
 * application clock is a hand-moved {@link MutableClock}, and the Payphone budget is shrunk to 6 links per minute (one slot
 * every 10 seconds) with a 30 second maximum queue wait, so a burst of pays has exact, easy to read slots: with the clock at
 * {@code t0} a burst gets the slots t0, t0+10s, t0+20s and t0+30s and the fifth pay is refused (wait 40 s &gt; 30 s).
 */
@Import(QueueTestSupport.ClockConfig.class)
@TestPropertySource(properties = { "kodicia.gateways.payphone.links-per-minute=6",
		"kodicia.gateways.payphone.max-queue-wait=30s" })
public abstract class QueueTestSupport extends PayphoneTestSupport {

	/** The budget the tests configure: 6 links per minute, one slot every 10 seconds. */
	static final long SPACING_SECONDS = 10;
	/** The maximum queue wait the tests configure. */
	static final long MAX_WAIT_SECONDS = 30;

	@TestConfiguration
	static class ClockConfig {

		@Bean
		@Primary
		MutableClock queueTestClock() {
			return new MutableClock(Instant.now());
		}
	}

	@Autowired
	MutableClock clock;

	final ObjectMapper json = new ObjectMapper();
	/** The clock reading at every link creation request that reached the fake Payphone server. */
	final List<Instant> linkCreations = new CopyOnWriteArrayList<>();

	/** The clock starts at the real now (microsecond precision, as the database stores it): sessions seeded at the real now stay valid. */
	@BeforeEach
	void startClock() {
		clock.set(Instant.now().truncatedTo(ChronoUnit.MICROS));
		linkCreations.clear();
		PAYPHONE.createLink = r -> {
			linkCreations.add(clock.instant());
			return Reply.ok("https://payp.page.link/aYu55");
		};
	}

	/** One pay attempt: the seeded session, the HTTP status, the headers and the parsed body. */
	record Paid(Seeded seeded, int status, JsonNode body, String contentType, String retryAfter, String raw) {
	}

	Paid payOnce(Merchant m) throws Exception {
		return payOnce(m, seedOpenSession(m, "10.00"));
	}

	Paid payOnce(Merchant m, Seeded s) throws Exception {
		var response = pay(s.token()).andReturn().getResponse();
		String raw = response.getContentAsString();
		return new Paid(s, response.getStatus(), raw.isBlank() ? null : json.readTree(raw), response.getContentType(),
				response.getHeader("Retry-After"), raw);
	}

	/** {@code n} pays of the same merchant at the current instant, in order. */
	List<Paid> burst(Merchant m, int n) throws Exception {
		List<Paid> out = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			out.add(payOnce(m));
		}
		return out;
	}

	JsonNode resultOf(Seeded s) throws Exception {
		return json.readTree(result(s.token()).andReturn().getResponse().getContentAsString());
	}

	static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	/** Writes the pending entity changes so plain SQL sees them, and detaches everything so entities are re-read. */
	void sync() {
		flush();
		clearEntities();
	}

	@jakarta.persistence.PersistenceContext
	jakarta.persistence.EntityManager em;

	/** Flushes only when a test-managed transaction is active (the committed-flow subclasses run without one). */
	void flush() {
		if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
			em.flush();
		}
	}

	void clearEntities() {
		if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
			em.clear();
		}
	}

	Instant instantOf(String sql, Object... args) {
		flush();
		Timestamp ts = jdbc.queryForObject(sql, Timestamp.class, args);
		return ts == null ? null : ts.toInstant();
	}

	Instant linkSlotOf(Long transactionId) {
		return instantOf("select link_slot_at from transactions where id = ?", transactionId);
	}

	Instant nextLinkSlotOf(Merchant m) {
		flush();
		List<Timestamp> rows = jdbc.queryForList(
				"select next_link_slot from gateway_rate_state where tenant_gateway_id = ?", Timestamp.class,
				m.tenantGateway().getId());
		return rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).toInstant();
	}

	long rateStateRows(Merchant m) {
		flush();
		return jdbc.queryForObject("select count(*) from gateway_rate_state where tenant_gateway_id = ?", Long.class,
				m.tenantGateway().getId());
	}

	/** Transaction of the paid session. */
	Transaction transactionOf(Seeded s) {
		flush();
		return transactions.findByCheckoutSessionId(s.session().getId()).orElseThrow();
	}

	Long transactionIdOf(Seeded s) {
		flush();
		return jdbc.queryForObject("select id from transactions where checkout_session_id = ?", Long.class,
				s.session().getId());
	}

	/** The event types of the transaction in order, as stored (event_type column). */
	List<String> eventTypes(Long transactionId) {
		flush();
		return jdbc.queryForList("select event_type from transaction_events where transaction_id = ? order by id",
				String.class, transactionId);
	}

	/** One stored event as "TYPE|REASON|SOURCE|FROM>TO" (a null reason prints as "-"). */
	List<String> eventRows(Long transactionId) {
		flush();
		return jdbc.queryForList("select event_type || '|' || coalesce(reason_code, '-') || '|' || source || '|' "
				+ "|| coalesce(from_status, '-') || '>' || to_status from transaction_events where transaction_id = ? "
				+ "order by id", String.class, transactionId);
	}

	String statusOfId(Long transactionId) {
		flush();
		return jdbc.queryForObject("select status from transactions where id = ?", String.class, transactionId);
	}

	/** Creates the gateway's rate state row when it is absent and sets its status bucket directly (T28b tests). */
	void setBucket(Merchant m, String tokens, Instant refilledAt) {
		flush();
		Long gatewayId = m.tenantGateway().getId();
		jdbc.update("insert into gateway_rate_state (tenant_gateway_id, version) values (?, 0) on conflict do nothing",
				gatewayId);
		jdbc.update("update gateway_rate_state set status_tokens = ?, status_refilled_at = ? where tenant_gateway_id = ?",
				new java.math.BigDecimal(tokens), Timestamp.from(refilledAt), gatewayId);
		clearEntities();
	}

	/** The stored status tokens of the gateway, or null when there is no row or it was never used. */
	java.math.BigDecimal bucketTokens(Merchant m) {
		flush();
		List<java.math.BigDecimal> rows = jdbc.queryForList(
				"select status_tokens from gateway_rate_state where tenant_gateway_id = ?", java.math.BigDecimal.class,
				m.tenantGateway().getId());
		return rows.isEmpty() ? null : rows.get(0);
	}

	Instant bucketRefilledAt(Merchant m) {
		flush();
		List<Timestamp> rows = jdbc.queryForList(
				"select status_refilled_at from gateway_rate_state where tenant_gateway_id = ?", Timestamp.class,
				m.tenantGateway().getId());
		return rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).toInstant();
	}

	/** Runs the worker until nothing is due any more, with the clock at {@code at}; returns the jobs claimed in total. */
	int drainWorkerAt(Instant at) {
		flush();
		clearEntities();
		clock.set(at);
		int total = 0;
		int claimed;
		do {
			claimed = worker.runOnce();
			total += claimed;
			flush();
			clearEntities();
		}
		while (claimed > 0);
		return total;
	}

	/** Runs the worker once with the clock at {@code at}. */
	int runWorkerAt(Instant at) {
		flush();
		clearEntities();
		clock.set(at);
		int claimed = worker.runOnce();
		flush();
		clearEntities();
		return claimed;
	}
}
