package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * Aggregate (GROUP BY) queries behind the reports. Everything is computed by the database and always scoped to one
 * tenant and to the half-open range {@code [from, to)}; no transaction entity is ever loaded.
 */
@Repository
public class TransactionReportRepository {

	/** Count and USD sum of one status. */
	public record StatusRow(TransactionStatus status, long count, BigDecimal amount) {
	}

	/** Count and USD sum of one status on one gateway of the tenant. */
	public record GatewayStatusRow(String gatewayCode, TransactionStatus status, long count, BigDecimal amount) {
	}

	/**
	 * One local day: {@code localEpochDay} is {@link java.time.LocalDate#toEpochDay()} of the day in the requested zone
	 * offset.
	 */
	public record DayRow(long localEpochDay, long count, long approvedCount, BigDecimal approvedAmount) {
	}

	private static final String APPROVED = "com.kodicia.billing.transactions.domain.TransactionStatus.APPROVED";
	private static final long SECONDS_PER_DAY = 86_400L;

	@PersistenceContext
	private EntityManager em;

	public List<StatusRow> totalsByStatus(Long tenantId, Instant from, Instant to) {
		List<Object[]> rows = em.createQuery("select t.status, count(t), sum(t.amount) from Transaction t "
				+ "where t.tenantId = :tenantId and t.createdAt >= :from and t.createdAt < :to group by t.status",
				Object[].class).setParameter("tenantId", tenantId).setParameter("from", from).setParameter("to", to)
				.getResultList();
		return rows.stream().map(r -> new StatusRow((TransactionStatus) r[0], ((Number) r[1]).longValue(), money(r[2])))
				.toList();
	}

	public List<GatewayStatusRow> totalsByGatewayAndStatus(Long tenantId, Instant from, Instant to) {
		List<Object[]> rows = em.createQuery("select g.code, t.status, count(t), sum(t.amount) from Transaction t "
				+ "join TenantGateway tg on tg.id = t.tenantGatewayId join tg.gateway g "
				+ "where t.tenantId = :tenantId and tg.tenantId = :tenantId and t.createdAt >= :from "
				+ "and t.createdAt < :to group by g.code, t.status order by g.code", Object[].class)
				.setParameter("tenantId", tenantId).setParameter("from", from).setParameter("to", to).getResultList();
		return rows.stream().map(r -> new GatewayStatusRow((String) r[0], (TransactionStatus) r[1],
				((Number) r[2]).longValue(), money(r[3]))).toList();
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

	private static BigDecimal money(Object sum) {
		return sum == null ? new BigDecimal("0.00") : new BigDecimal(sum.toString()).setScale(2, RoundingMode.HALF_UP);
	}
}
