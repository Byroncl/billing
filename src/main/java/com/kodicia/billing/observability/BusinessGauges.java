package com.kodicia.billing.observability;

import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The transaction and outbox gauges. A scheduler calls {@link #refresh()} every 15 s: one small grouped query per area
 * (never a query per scrape), over indexes that already exist. A scrape only reads the last snapshot, so it costs no
 * database work and keeps answering while the database is down (the values are then the last known ones; the age gauges keep
 * growing because they are computed against the clock at scrape time).
 *
 * <p>Labels are bounded: transaction status, outbox job type and status, gateway code. Nothing per tenant, per transaction
 * or per person. Outbox DONE and SKIPPED rows are deliberately not counted: they only grow, the actionable states are
 * PENDING, PROCESSING and DEAD, and counting the whole table every 15 s would not be cheap.
 */
@Component
public class BusinessGauges implements MeterBinder {

	/** Outbox states that are counted (see the class comment). */
	static final List<OutboxStatus> OUTBOX_STATES = List.of(OutboxStatus.PENDING, OutboxStatus.PROCESSING,
			OutboxStatus.DEAD);

	private static final String LAST_24H = "select status, count(*) from transactions where created_at >= ? group by status";
	/** In-flight rows per status and gateway code; bounded by a created_at range so the (created_at, status) index serves it. */
	private static final String IN_FLIGHT = "select t.status, g.code, count(*), min(t.created_at) from transactions t "
			+ "join tenant_gateways tg on tg.id = t.tenant_gateway_id join gateways g on g.id = tg.gateway_id "
			+ "where t.created_at >= ? and t.status in ('PENDING', 'QUEUED', 'AWAITING_PAYMENT') group by t.status, g.code";
	private static final String OUTBOX = "select type, status, count(*), "
			+ "min(case when status = 'PENDING' and next_attempt_at <= ? then next_attempt_at end) from outbox_jobs "
			+ "where status in ('PENDING', 'PROCESSING', 'DEAD') group by type, status";

	/** What the last successful refresh saw. Immutable, swapped as a whole. */
	private record Snapshot(Map<TransactionStatus, Long> last24h, Map<TransactionStatus, Long> inFlight,
			Map<String, Long> queueDepth, Instant oldestInFlight, Map<String, Long> outboxCounts,
			Map<String, Instant> oldestDue) {

		static Snapshot empty() {
			return new Snapshot(Map.of(), Map.of(), Map.of(), null, Map.of(), Map.of());
		}
	}

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final Duration inFlightLookback;
	private final List<String> knownOutboxTypes;
	private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(Snapshot.empty());
	private final Set<String> registered = ConcurrentHashMap.newKeySet();
	private volatile MeterRegistry registry;

	public BusinessGauges(JdbcTemplate jdbc, Clock clock, List<OutboxJobHandler> handlers,
			@org.springframework.beans.factory.annotation.Value("${kodicia.observability.in-flight-lookback:7d}") Duration inFlightLookback) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.inFlightLookback = inFlightLookback;
		this.knownOutboxTypes = handlers.stream().map(OutboxJobHandler::type).sorted().toList();
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		this.registry = registry;
		for (TransactionStatus status : TransactionStatus.values()) {
			register("kodicia.transactions", "Transactions created in the last 24 hours, by status", "status",
					status.name(), s -> s.last24h().getOrDefault(status, 0L));
		}
		for (TransactionStatus status : TransactionStatus.IN_FLIGHT) {
			register("kodicia.transactions.in.flight", "Transactions not settled yet, by status", "status",
					status.name(), s -> s.inFlight().getOrDefault(status, 0L));
		}
		Gauge.builder("kodicia.oldest.in.flight.seconds", this, g -> g.age(g.snapshot.get().oldestInFlight()))
				.description("Age of the oldest transaction that is still in flight").baseUnit("seconds")
				.strongReference(true).register(registry);
		for (String type : knownOutboxTypes) {
			registerOutboxType(type);
		}
	}

	/** Reads the database once per area and swaps the snapshot. Throws on a database failure; the scheduler contains it. */
	public void refresh() {
		Instant now = clock.instant();
		Timestamp since24h = Timestamp.from(now.minus(Duration.ofHours(24)));
		Map<TransactionStatus, Long> last24h = new EnumMap<>(TransactionStatus.class);
		jdbc.query(LAST_24H, rs -> {
			last24h.put(TransactionStatus.valueOf(rs.getString(1)), rs.getLong(2));
		}, since24h);

		Map<TransactionStatus, Long> inFlight = new EnumMap<>(TransactionStatus.class);
		Map<String, Long> queueDepth = new HashMap<>();
		Instant[] oldest = new Instant[1];
		jdbc.query(IN_FLIGHT, rs -> {
			TransactionStatus status = TransactionStatus.valueOf(rs.getString(1));
			long count = rs.getLong(3);
			inFlight.merge(status, count, Long::sum);
			if (status == TransactionStatus.QUEUED) {
				queueDepth.merge(rs.getString(2), count, Long::sum);
			}
			Instant created = rs.getTimestamp(4).toInstant();
			if (oldest[0] == null || created.isBefore(oldest[0])) {
				oldest[0] = created;
			}
		}, Timestamp.from(now.minus(inFlightLookback)));

		Map<String, Long> outboxCounts = new HashMap<>();
		Map<String, Instant> oldestDue = new HashMap<>();
		jdbc.query(OUTBOX, rs -> {
			String type = rs.getString(1);
			outboxCounts.put(outboxKey(type, rs.getString(2)), rs.getLong(3));
			Timestamp due = rs.getTimestamp(4);
			if (due != null) {
				oldestDue.merge(type, due.toInstant(), (a, b) -> a.isBefore(b) ? a : b);
			}
		}, Timestamp.from(now));

		Set<String> types = new TreeSet<>(outboxCounts.keySet().stream().map(k -> k.substring(0, k.indexOf('|')))
				.collect(Collectors.toSet()));
		snapshot.set(new Snapshot(last24h, inFlight, queueDepth, oldest[0], outboxCounts, oldestDue));
		for (String gateway : queueDepth.keySet()) {
			registerGateway(gateway);
		}
		for (String type : types) {
			registerOutboxType(type);
		}
	}

	private static String outboxKey(String type, String status) {
		return type + "|" + status;
	}

	private double age(Instant since) {
		return since == null ? 0 : Math.max(0, Duration.between(since, clock.instant()).toMillis() / 1000.0);
	}

	private void registerGateway(String gateway) {
		register("kodicia.payment.queue.depth", "Transactions waiting QUEUED for a payment link slot, by gateway code",
				"gateway", gateway, s -> s.queueDepth().getOrDefault(gateway, 0L));
	}

	private void registerOutboxType(String type) {
		for (OutboxStatus status : OUTBOX_STATES) {
			register("kodicia.outbox.jobs", "Outbox jobs by type and status (PENDING, PROCESSING, DEAD)", "type", type,
					"status", status.name(), s -> s.outboxCounts().getOrDefault(outboxKey(type, status.name()), 0L));
		}
		register("kodicia.outbox.dead.jobs", "Outbox jobs that ran out of attempts, by type", "type", type,
				s -> s.outboxCounts().getOrDefault(outboxKey(type, OutboxStatus.DEAD.name()), 0L));
		if (registered.add("kodicia.outbox.oldest.due.seconds|" + type)) {
			Gauge.builder("kodicia.outbox.oldest.due.seconds", this, g -> g.age(g.snapshot.get().oldestDue().get(type)))
					.description("Age of the oldest PENDING outbox job whose time has come, by type").baseUnit("seconds")
					.tag("type", type).strongReference(true).register(registry);
		}
	}

	/** Registers one gauge once; {@code tags} are alternating label names and values. */
	private void register(String name, String description, String tagName, String tagValue,
			ToDoubleFunction<Snapshot> value) {
		register(name, description, new String[] { tagName, tagValue }, value);
	}

	private void register(String name, String description, String tagName, String tagValue, String tagName2,
			String tagValue2, ToDoubleFunction<Snapshot> value) {
		register(name, description, new String[] { tagName, tagValue, tagName2, tagValue2 }, value);
	}

	private void register(String name, String description, String[] tags, ToDoubleFunction<Snapshot> value) {
		if (registry == null || !registered.add(name + "|" + String.join("|", tags))) {
			return;
		}
		Gauge.builder(name, this, g -> value.applyAsDouble(g.snapshot.get())).description(description).tags(tags)
				.strongReference(true).register(registry);
	}
}
