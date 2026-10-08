package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

/**
 * Aggregate (GROUP BY) queries behind the reports. Everything is computed by the database and scoped to one tenant
 * (or, for the admin variants, to none: separate statements, never a nullable filter) and to the half-open range {@code [from, to)}; no transaction entity is ever loaded.
 */
@Repository
public class TransactionReportRepository {

	/** Count and USD sum of one status; {@code refunded} is the part of it that was refunded (COMPLETED refunds of those transactions). */
	public record StatusRow(TransactionStatus status, long count, BigDecimal amount, BigDecimal refunded) {

		public StatusRow(TransactionStatus status, long count, BigDecimal amount) {
			this(status, count, amount, new BigDecimal("0.00"));
		}
	}

	/** Count and USD sum of one status on one gateway of the tenant. */
	public record GatewayStatusRow(String gatewayCode, TransactionStatus status, long count, BigDecimal amount,
			BigDecimal refunded) {
	}

	/**
	 * One local day: {@code localEpochDay} is {@link java.time.LocalDate#toEpochDay()} of the day in the requested zone
	 * offset.
	 */
	public record DayRow(long localEpochDay, long count, long approvedCount, BigDecimal approvedAmount) {
	}

	/** One tenant of the cross-tenant ranking with its per-status figures (zero rows for statuses it has none of). */
	public record TenantRankRow(UUID publicId, String name, String slug, StatusRow pending, StatusRow approved,
			StatusRow declined, StatusRow failed, StatusRow canceled, StatusRow expired) {
	}

	/**
	 * Monthly usage of one tenant that has at least one monthly limit configured ({@code countLimit} and
	 * {@code amountLimit} are null when that limit is not set); in-flight + APPROVED only, like the limits enforcer.
	 */
	public record LimitUsageRow(UUID tenantPublicId, String tenantName, Integer countLimit, BigDecimal amountLimit,
			long usedCount, BigDecimal usedAmount, BigDecimal refundedAmount) {
	}

	private static final String STATUS_PREFIX = "com.kodicia.billing.transactions.domain.TransactionStatus.";
	private static final String APPROVED = STATUS_PREFIX + "APPROVED";
	/** The in-flight statuses (the "pending" bucket) and those the limits count, both from the one definition. */
	private static final String IN_FLIGHT = inList(TransactionStatus.IN_FLIGHT);
	private static final String COUNTED_FOR_LIMITS = inList(TransactionStatus.COUNTED_FOR_LIMITS);
	private static final long SECONDS_PER_DAY = 86_400L;

	@PersistenceContext
	private EntityManager em;

	public List<StatusRow> totalsByStatus(Long tenantId, Instant from, Instant to) {
		List<Object[]> rows = em.createQuery("select t.status, count(t), sum(t.amount), sum(t.refundedAmount) from Transaction t "
				+ "where t.tenantId = :tenantId and t.createdAt >= :from and t.createdAt < :to group by t.status",
				Object[].class).setParameter("tenantId", tenantId).setParameter("from", from).setParameter("to", to)
				.getResultList();
		return rows.stream().map(r -> new StatusRow((TransactionStatus) r[0], ((Number) r[1]).longValue(), money(r[2]), money(r[3])))
				.toList();
	}

	public List<GatewayStatusRow> totalsByGatewayAndStatus(Long tenantId, Instant from, Instant to) {
		List<Object[]> rows = em.createQuery("select g.code, t.status, count(t), sum(t.amount), sum(t.refundedAmount) from Transaction t "
				+ "join TenantGateway tg on tg.id = t.tenantGatewayId join tg.gateway g "
				+ "where t.tenantId = :tenantId and tg.tenantId = :tenantId and t.createdAt >= :from "
				+ "and t.createdAt < :to group by g.code, t.status order by g.code", Object[].class)
				.setParameter("tenantId", tenantId).setParameter("from", from).setParameter("to", to).getResultList();
		return rows.stream().map(r -> new GatewayStatusRow((String) r[0], (TransactionStatus) r[1],
				((Number) r[2]).longValue(), money(r[3]), money(r[4]))).toList();
	}

	/**
	 * Per-day totals where a day starts at local midnight of a zone whose UTC offset is the constant
	 * {@code offsetSeconds} over the whole range. The day is {@code floor((epochSeconds + offset) / 86400)}, which
	 * is the local epoch day, so it needs no time-zone function in the database (only {@code EXTRACT(EPOCH ...)},
	 * available on H2 and PostgreSQL). The offset is inlined as a numeric literal because PostgreSQL rejects a bind
	 * parameter that appears in both the select list and the GROUP BY expression; it is a {@code long}, never user
	 * text.
	 */
	public List<DayRow> dailyTotals(Long tenantId, Instant from, Instant to, long offsetSeconds) {
		String day = "floor((extract(epoch from t.createdAt) + (" + offsetSeconds + ")) / " + SECONDS_PER_DAY + ")";
		List<Object[]> rows = em.createQuery("select " + day + ", count(t), "
				+ "sum(case when t.status = " + APPROVED + " then 1 else 0 end), "
				+ "sum(case when t.status = " + APPROVED + " then t.amount else 0 end) from Transaction t "
				+ "where t.tenantId = :tenantId and t.createdAt >= :from and t.createdAt < :to group by " + day
				+ " order by " + day, Object[].class).setParameter("tenantId", tenantId).setParameter("from", from)
				.setParameter("to", to).getResultList();
		return rows.stream().map(r -> new DayRow(((Number) r[0]).longValue(), ((Number) r[1]).longValue(),
				((Number) r[2]).longValue(), money(r[3]))).toList();
	}

	// ---------------- cross-tenant (admin) variants ----------------
	// Each one is its own JPQL string WITHOUT a tenant condition: a nullable ":tenantId is null or ..." filter breaks
	// PostgreSQL parameter typing, so "with tenant" and "all tenants" are separate statements.

	public List<StatusRow> totalsByStatusAllTenants(Instant from, Instant to) {
		List<Object[]> rows = em.createQuery("select t.status, count(t), sum(t.amount), sum(t.refundedAmount) from Transaction t "
				+ "where t.createdAt >= :from and t.createdAt < :to group by t.status", Object[].class)
				.setParameter("from", from).setParameter("to", to).getResultList();
		return rows.stream().map(r -> new StatusRow((TransactionStatus) r[0], ((Number) r[1]).longValue(), money(r[2]), money(r[3])))
				.toList();
	}

	public List<GatewayStatusRow> totalsByGatewayAndStatusAllTenants(Instant from, Instant to) {
		List<Object[]> rows = em.createQuery("select g.code, t.status, count(t), sum(t.amount), sum(t.refundedAmount) from Transaction t "
				+ "join TenantGateway tg on tg.id = t.tenantGatewayId join tg.gateway g "
				+ "where t.createdAt >= :from and t.createdAt < :to group by g.code, t.status order by g.code",
				Object[].class).setParameter("from", from).setParameter("to", to).getResultList();
		return rows.stream().map(r -> new GatewayStatusRow((String) r[0], (TransactionStatus) r[1],
				((Number) r[2]).longValue(), money(r[3]), money(r[4]))).toList();
	}

	/** Same day bucketing as {@link #dailyTotals}, across all tenants. */
	public List<DayRow> dailyTotalsAllTenants(Instant from, Instant to, long offsetSeconds) {
		String day = "floor((extract(epoch from t.createdAt) + (" + offsetSeconds + ")) / " + SECONDS_PER_DAY + ")";
		List<Object[]> rows = em.createQuery("select " + day + ", count(t), "
				+ "sum(case when t.status = " + APPROVED + " then 1 else 0 end), "
				+ "sum(case when t.status = " + APPROVED + " then t.amount else 0 end) from Transaction t "
				+ "where t.createdAt >= :from and t.createdAt < :to group by " + day + " order by " + day,
				Object[].class).setParameter("from", from).setParameter("to", to).getResultList();
		return rows.stream().map(r -> new DayRow(((Number) r[0]).longValue(), ((Number) r[1]).longValue(),
				((Number) r[2]).longValue(), money(r[3]))).toList();
	}

	/**
	 * The top {@code limit} tenants of the range by approved amount (then name, then internal id), only tenants with
	 * transactions in it. One statement: the per-status figures are conditional aggregates, the ordering and the
	 * limit are applied by the database.
	 */
	public List<TenantRankRow> rankTenants(Instant from, Instant to, int limit) {
		String approvedAmount = "sum(case when t.status = " + APPROVED + " then t.amount else 0 end)";
		// pending = every in-flight status; canceled and expired are their own buckets.
		List<Object[]> rows = em.createQuery("select tn.publicId, tn.name, tn.slug, "
				+ statusColumns("t.status in (" + IN_FLIGHT + ")") + ", " + statusColumns(is(TransactionStatus.APPROVED)) + ", "
				+ statusColumns(is(TransactionStatus.DECLINED)) + ", " + statusColumns(is(TransactionStatus.FAILED)) + ", "
				+ statusColumns(is(TransactionStatus.CANCELED)) + ", " + statusColumns(is(TransactionStatus.EXPIRED)) + ", sum(t.refundedAmount)"
				+ " from Transaction t join Tenant tn on tn.id = t.tenantId "
				+ "where t.createdAt >= :from and t.createdAt < :to group by tn.id, tn.publicId, tn.name, tn.slug "
				+ "order by " + approvedAmount + " desc, tn.name asc, tn.id asc", Object[].class)
				.setParameter("from", from).setParameter("to", to).setMaxResults(limit).getResultList();
		return rows.stream().map(r -> new TenantRankRow((UUID) r[0], (String) r[1], (String) r[2], status(TransactionStatus.PENDING, r[3], r[4]),
				status(TransactionStatus.APPROVED, r[5], r[6], r[15]), status(TransactionStatus.DECLINED, r[7], r[8]),
				status(TransactionStatus.FAILED, r[9], r[10]), status(TransactionStatus.CANCELED, r[11], r[12]),
				status(TransactionStatus.EXPIRED, r[13], r[14]))).toList();
	}

	/** Enum literals of the statuses as a JPQL list, for example {@code a.PENDING, a.QUEUED}; never user input. */
	private static String inList(Collection<TransactionStatus> statuses) {
		return statuses.stream().map(s -> STATUS_PREFIX + s.name()).collect(Collectors.joining(", "));
	}

	/** Count and amount of the transactions matching {@code condition} (conditional aggregates, one statement). */
	private static String statusColumns(String condition) {
		return "sum(case when " + condition + " then 1 else 0 end), sum(case when " + condition
				+ " then t.amount else 0 end)";
	}

	private static String is(TransactionStatus status) {
		return "t.status = " + STATUS_PREFIX + status.name();
	}

	private static StatusRow status(TransactionStatus status, Object count, Object amount) {
		return new StatusRow(status, ((Number) count).longValue(), money(amount));
	}

	/** Like the above with the refunded part (only the approved bucket can have one). */
	private static StatusRow status(TransactionStatus status, Object count, Object amount, Object refunded) {
		return new StatusRow(status, ((Number) count).longValue(), money(amount), money(refunded));
	}

	/**
	 * Tenants with a monthly count or amount limit whose usage in {@code [from, to)} (in-flight + APPROVED, exactly the
	 * limits enforcer's rule: the amount is NET of refunds) is at least {@code threshold} percent. The percentage the API shows is
	 * {@code used * 100 / limit} rounded HALF_UP to 2 decimals, so {@code rounded >= threshold} is exactly
	 * {@code used * 100 * 200 >= (threshold * 200 - 1) * limit}; that integer form is evaluated in HAVING, so only
	 * alerting tenants leave the database (one light row each, no entities). The bound is inlined as a {@code long}
	 * (never user text), not bound as a parameter, so PostgreSQL types it from the operands.
	 */
	public List<LimitUsageRow> limitUsageAtOrAbove(Instant from, Instant to, int threshold) {
		long bound = threshold * 200L - 1;
		String count = "l.monthlyTransactionCountLimit";
		String amount = "l.monthlyTransactionAmountLimit";
		List<Object[]> rows = em.createQuery("select tn.publicId, tn.name, " + count + ", " + amount
				+ ", count(t), sum(t.amount - t.refundedAmount), sum(t.refundedAmount) from TenantLimits l join Tenant tn on tn.id = l.tenantId "
				+ "left join Transaction t on t.tenantId = l.tenantId and t.status in (" + COUNTED_FOR_LIMITS
				+ ") and t.createdAt >= :from and t.createdAt < :to "
				+ "where " + count + " is not null or " + amount + " is not null "
				+ "group by tn.id, tn.publicId, tn.name, " + count + ", " + amount + " "
				+ "having (" + count + " is not null and count(t) * 20000 >= " + bound + " * " + count + ") "
				+ "or (" + amount + " is not null and coalesce(sum(t.amount - t.refundedAmount), 0) * 20000 >= " + bound + " * " + amount
				+ ")", Object[].class).setParameter("from", from).setParameter("to", to).getResultList();
		return rows.stream().map(r -> new LimitUsageRow((UUID) r[0], (String) r[1], (Integer) r[2], (BigDecimal) r[3],
				((Number) r[4]).longValue(), money(r[5]), money(r[6]))).toList();
	}

	/** In-flight transactions (any in-flight status) created strictly before {@code cutoff}, whatever the tenant or month. */
	public long countPendingCreatedBefore(Instant cutoff) {
		return em.createQuery("select count(t) from Transaction t where t.status in (" + IN_FLIGHT
				+ ") and t.createdAt < :cutoff", Long.class).setParameter("cutoff", cutoff).getSingleResult();
	}

	private static BigDecimal money(Object sum) {
		return sum == null ? new BigDecimal("0.00") : new BigDecimal(sum.toString()).setScale(2, RoundingMode.HALF_UP);
	}
}
