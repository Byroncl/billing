package com.kodicia.billing.ops;

import com.kodicia.billing.outbox.OutboxStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

/**
 * Read-only outbox queries for the admin ops API. A job is read together with its owning transaction and tenant in ONE
 * projection (left joins: a job whose transaction is gone still shows), so a page costs one data statement plus one count
 * statement and a summary two statements, whatever the number of jobs, transactions or tenants. The payload and the
 * internal ids are never selected. The WHERE clause is built from the filters that are present; only whitelisted property
 * names reach the ORDER BY.
 */
@Repository
public class OutboxOpsQueries {

	/** One job with its owning transaction and tenant, by public ids only. */
	public record JobRow(UUID publicId, String type, OutboxStatus status, int attempts, int maxAttempts,
			Instant nextAttemptAt, Instant lockedAt, Instant deadlineAt, String lastError, Instant createdAt,
			Instant updatedAt, UUID transactionPublicId, UUID tenantPublicId, String tenantName, String tenantSlug) {
	}

	/** The filters of the list; every one is optional and they combine with AND. */
	public record Filter(String type, OutboxStatus status, Instant dueBefore, UUID transactionPublicId) {
	}

	private static final String SELECT = "select j.publicId, j.type, j.status, j.attempts, j.maxAttempts, j.nextAttemptAt, "
			+ "j.lockedAt, j.deadlineAt, j.lastError, j.createdAt, j.updatedAt, t.publicId, tn.publicId, tn.name, tn.slug";
	private static final String FROM = " from OutboxJob j left join Transaction t on t.id = j.aggregateId "
			+ "left join Tenant tn on tn.id = t.tenantId";
	/** The entity properties the page request can sort by (the page request already restricts them to a whitelist). */
	private static final Set<String> SORTABLE = Set.of("createdAt", "updatedAt", "nextAttemptAt", "attempts", "status",
			"type", "id");

	@PersistenceContext
	private EntityManager em;

	/** Jobs per (type, status): one grouped statement. */
	public List<Object[]> countsByTypeAndStatus() {
		return em.createQuery("select j.type, j.status, count(j) from OutboxJob j group by j.type, j.status", Object[].class)
				.getResultList();
	}

	/** The earliest next attempt per type among the PENDING jobs already due at {@code now}: one grouped statement. */
	public List<Object[]> oldestDuePerType(Instant now) {
		return em.createQuery("select j.type, min(j.nextAttemptAt) from OutboxJob j where j.status = :pending "
				+ "and j.nextAttemptAt <= :now group by j.type", Object[].class)
				.setParameter("pending", OutboxStatus.PENDING).setParameter("now", now).getResultList();
	}

	public Page<JobRow> search(Filter filter, Pageable pageable) {
		List<String> conditions = new ArrayList<>();
		Map<String, Object> params = new LinkedHashMap<>();
		if (filter.type() != null) {
			conditions.add("j.type = :type");
			params.put("type", filter.type());
		}
		if (filter.status() != null) {
			conditions.add("j.status = :status");
			params.put("status", filter.status());
		}
		if (filter.dueBefore() != null) {
			conditions.add("j.nextAttemptAt <= :dueBefore");
			params.put("dueBefore", filter.dueBefore());
		}
		if (filter.transactionPublicId() != null) {
			conditions.add("t.publicId = :transactionPublicId");
			params.put("transactionPublicId", filter.transactionPublicId());
		}
		String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);

		TypedQuery<Object[]> data = em.createQuery(SELECT + FROM + where + orderBy(pageable.getSort()), Object[].class);
		TypedQuery<Long> count = em.createQuery("select count(j)" + FROM + where, Long.class);
		params.forEach((name, value) -> {
			data.setParameter(name, value);
			count.setParameter(name, value);
		});
		data.setFirstResult((int) pageable.getOffset()).setMaxResults(pageable.getPageSize());
		List<JobRow> rows = data.getResultList().stream().map(OutboxOpsQueries::row).toList();
		return new PageImpl<>(rows, pageable, count.getSingleResult());
	}

	public Optional<JobRow> findByPublicId(UUID publicId) {
		return em.createQuery(SELECT + FROM + " where j.publicId = :publicId", Object[].class)
				.setParameter("publicId", publicId).getResultList().stream().findFirst().map(OutboxOpsQueries::row);
	}

	private static String orderBy(Sort sort) {
		List<String> orders = new ArrayList<>();
		for (Sort.Order order : sort) {
			if (!SORTABLE.contains(order.getProperty())) {
				throw new IllegalArgumentException("Not a sortable property: " + order.getProperty());
			}
			orders.add("j." + order.getProperty() + (order.isAscending() ? " asc" : " desc"));
		}
		return orders.isEmpty() ? " order by j.createdAt desc, j.id asc" : " order by " + String.join(", ", orders);
	}

	private static JobRow row(Object[] r) {
		return new JobRow((UUID) r[0], (String) r[1], (OutboxStatus) r[2], ((Number) r[3]).intValue(),
				((Number) r[4]).intValue(), (Instant) r[5], (Instant) r[6], (Instant) r[7], (String) r[8], (Instant) r[9],
				(Instant) r[10], (UUID) r[11], (UUID) r[12], (String) r[13], (String) r[14]);
	}
}
