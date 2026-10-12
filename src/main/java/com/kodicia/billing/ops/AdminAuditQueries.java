package com.kodicia.billing.ops;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

/**
 * Read-only paged audit query for the admin API: ONE data statement plus ONE count statement whatever the number of rows,
 * with the actor joined in (only the public id and the name leave this class). The WHERE clause is built from the filters
 * that are present; only whitelisted property names reach the ORDER BY.
 */
@Repository
public class AdminAuditQueries {

	/** One audit entry as read: the actor's public id and name come from the join, never an internal id. */
	public record Row(AdminAction action, AuditTargetType targetType, UUID targetPublicId, AuditResult result,
			Instant occurredAt, UUID actorPublicId, String actorFirstName, String actorLastName) {
	}

	/** The filters of the list; every one is optional and they combine with AND. */
	public record Filter(AdminAction action, UUID platformUserPublicId, Instant occurredFrom, Instant occurredTo,
			AuditResult resultCode) {
	}

	private static final String SELECT = "select a.action, a.targetType, a.targetPublicId, a.result, a.occurredAt, "
			+ "u.publicId, u.firstName, u.lastName";
	private static final String FROM = " from AdminAuditLog a join PlatformUser u on u.id = a.platformUserId";
	private static final Set<String> SORTABLE = Set.of("occurredAt", "action", "id");

	@PersistenceContext
	private EntityManager em;

	public Page<Row> search(Filter filter, Pageable pageable) {
		List<String> conditions = new ArrayList<>();
		Map<String, Object> params = new LinkedHashMap<>();
		if (filter.action() != null) {
			conditions.add("a.action = :action");
			params.put("action", filter.action());
		}
		if (filter.resultCode() != null) {
			conditions.add("a.result = :resultCode");
			params.put("resultCode", filter.resultCode());
		}
		if (filter.platformUserPublicId() != null) {
			conditions.add("u.publicId = :userPublicId");
			params.put("userPublicId", filter.platformUserPublicId());
		}
		if (filter.occurredFrom() != null) {
			conditions.add("a.occurredAt >= :occurredFrom");
			params.put("occurredFrom", filter.occurredFrom());
		}
		if (filter.occurredTo() != null) {
			conditions.add("a.occurredAt <= :occurredTo");
			params.put("occurredTo", filter.occurredTo());
		}
		String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);

		TypedQuery<Object[]> data = em.createQuery(SELECT + FROM + where + orderBy(pageable.getSort()), Object[].class);
		TypedQuery<Long> count = em.createQuery("select count(a)" + FROM + where, Long.class);
		params.forEach((name, value) -> {
			data.setParameter(name, value);
			count.setParameter(name, value);
		});
		data.setFirstResult((int) pageable.getOffset()).setMaxResults(pageable.getPageSize());
		List<Row> rows = data.getResultList().stream().map(AdminAuditQueries::row).toList();
		return new PageImpl<>(rows, pageable, count.getSingleResult());
	}

	private static String orderBy(Sort sort) {
		List<String> orders = new ArrayList<>();
		for (Sort.Order order : sort) {
			if (!SORTABLE.contains(order.getProperty())) {
				throw new IllegalArgumentException("Not a sortable property: " + order.getProperty());
			}
			orders.add("a." + order.getProperty() + (order.isAscending() ? " asc" : " desc"));
		}
		return orders.isEmpty() ? " order by a.occurredAt desc, a.id asc" : " order by " + String.join(", ", orders);
	}

	private static Row row(Object[] r) {
		return new Row((AdminAction) r[0], (AuditTargetType) r[1], (UUID) r[2], (AuditResult) r[3], (Instant) r[4],
				(UUID) r[5], (String) r[6], (String) r[7]);
	}
}
