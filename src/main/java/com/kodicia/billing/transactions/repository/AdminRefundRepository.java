package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.dto.AdminRefundFilter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import java.math.BigDecimal;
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
 * Read-only cross-tenant refund queries for the staff API. One JPQL projection joins the refund with its transaction and tenant, so
 * a page is ONE data statement plus ONE count statement whatever the number of tenants or refunds (no entity loading, no N+1). The
 * WHERE clause is built from the filters that are present, binding only those parameters (a nullable {@code :x is null or ...}
 * breaks PostgreSQL parameter typing). Only whitelisted property names reach the ORDER BY, never user text.
 */
@Repository
public class AdminRefundRepository {

	private static final String SELECT = "select r.publicId, t.publicId, tn.publicId, tn.name, tn.slug, r.amount, r.status, "
			+ "r.reasonCode, r.failureCode, r.requestedByKind, r.createdAt, r.updatedAt";
	private static final String FROM = " from Refund r join Transaction t on t.id = r.transactionId "
			+ "join Tenant tn on tn.id = r.tenantId";
	private static final Set<String> SORTABLE = Set.of("createdAt", "amount", "status", "id");

	@PersistenceContext
	private EntityManager em;

	/** A page of the refunds of every tenant, or of {@code tenantId} when given, with the filters ANDed. */
	public Page<AdminRefundRow> search(Long tenantId, AdminRefundFilter filter, Pageable pageable) {
		List<String> conditions = new ArrayList<>();
		Map<String, Object> params = new LinkedHashMap<>();
		if (tenantId != null) {
			conditions.add("r.tenantId = :tenantId");
			params.put("tenantId", tenantId);
		}
		if (filter.status() != null) {
			conditions.add("r.status = :status");
			params.put("status", filter.status());
		}
		if (filter.createdFrom() != null) {
			conditions.add("r.createdAt >= :createdFrom");
			params.put("createdFrom", filter.createdFrom());
		}
		if (filter.createdTo() != null) {
			conditions.add("r.createdAt <= :createdTo");
			params.put("createdTo", filter.createdTo());
		}
		String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);

		TypedQuery<Object[]> data = em.createQuery(SELECT + FROM + where + orderBy(pageable.getSort()), Object[].class);
		TypedQuery<Long> count = em.createQuery("select count(r)" + FROM + where, Long.class);
		params.forEach((name, value) -> {
			data.setParameter(name, value);
			count.setParameter(name, value);
		});
		data.setFirstResult((int) pageable.getOffset()).setMaxResults(pageable.getPageSize());
		List<AdminRefundRow> rows = data.getResultList().stream().map(AdminRefundRepository::row).toList();
		return new PageImpl<>(rows, pageable, count.getSingleResult());
	}

	/** One refund of any tenant by its public id. */
	public Optional<AdminRefundRow> findByPublicId(UUID publicId) {
		return em.createQuery(SELECT + FROM + " where r.publicId = :publicId", Object[].class)
				.setParameter("publicId", publicId).getResultList().stream().findFirst().map(AdminRefundRepository::row);
	}

	private static String orderBy(Sort sort) {
		List<String> orders = new ArrayList<>();
		for (Sort.Order order : sort) {
			if (!SORTABLE.contains(order.getProperty())) {
				throw new IllegalArgumentException("Not a sortable property: " + order.getProperty());
			}
			orders.add("r." + order.getProperty() + (order.isAscending() ? " asc" : " desc"));
		}
		return orders.isEmpty() ? " order by r.createdAt desc, r.id asc" : " order by " + String.join(", ", orders);
	}

	private static AdminRefundRow row(Object[] r) {
		return new AdminRefundRow((UUID) r[0], (UUID) r[1], (UUID) r[2], (String) r[3], (String) r[4], (BigDecimal) r[5],
				(RefundStatus) r[6], (RefundReason) r[7], (RefundFailureCode) r[8], (RequesterKind) r[9], (Instant) r[10],
				(Instant) r[11]);
	}
}
