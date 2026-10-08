package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.TransactionFilter;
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
 * Read-only cross-tenant transaction queries for the admin API. One JPQL projection joins the transaction with its tenant,
 * gateway and checkout session, so a page is ONE data statement plus ONE count statement whatever the number of tenants
 * (no entity loading, no N+1). The WHERE clause is built from the filters that are present, binding only those parameters:
 * a nullable {@code :x is null or ...} filter breaks PostgreSQL parameter typing. Only whitelisted property names reach the
 * ORDER BY, never user text.
 */
@Repository
public class AdminTransactionRepository {

	private static final String SELECT = "select t.id, t.publicId, cs.publicId, tn.publicId, tn.name, tn.slug, t.externalId, "
			+ "t.amount, t.description, g.code, t.status, t.gatewayReference, "
			+ "case when t.paymentUrl is null then 0 else 1 end, t.createdAt, t.updatedAt, t.refundedAmount";
	private static final String FROM = " from Transaction t join Tenant tn on tn.id = t.tenantId "
			+ "join TenantGateway tg on tg.id = t.tenantGatewayId join tg.gateway g "
			+ "join CheckoutSession cs on cs.id = t.checkoutSessionId";
	/** The entity properties the page request can sort by (PageRequests already restricts them to a whitelist). */
	private static final Set<String> SORTABLE = Set.of("createdAt", "amount", "status", "id");

	@PersistenceContext
	private EntityManager em;

	/** The internal id of the tenant with this public id, or empty. */
	public Optional<Long> findTenantId(UUID tenantPublicId) {
		return em.createQuery("select tn.id from Tenant tn where tn.publicId = :publicId", Long.class)
				.setParameter("publicId", tenantPublicId).getResultList().stream().findFirst();
	}

	/** A page of transactions of every tenant, or of {@code tenantId} when given, with the filters ANDed. */
	public Page<AdminTransactionRow> search(Long tenantId, TransactionFilter filter, Pageable pageable) {
		List<String> conditions = new ArrayList<>();
		Map<String, Object> params = new LinkedHashMap<>();
		if (tenantId != null) {
			conditions.add("t.tenantId = :tenantId");
			params.put("tenantId", tenantId);
		}
		TransactionStatus status = filter.status();
		if (status != null) {
			conditions.add("t.status = :status");
			params.put("status", status);
		}
		if (filter.externalId() != null && !filter.externalId().isBlank()) {
			conditions.add("t.externalId = :externalId");
			params.put("externalId", filter.externalId());
		}
		if (filter.gatewayCode() != null && !filter.gatewayCode().isBlank()) {
			conditions.add("g.code = :gatewayCode");
			params.put("gatewayCode", filter.gatewayCode());
		}
		if (filter.createdFrom() != null) {
			conditions.add("t.createdAt >= :createdFrom");
			params.put("createdFrom", filter.createdFrom());
		}
		if (filter.createdTo() != null) {
			conditions.add("t.createdAt <= :createdTo");
			params.put("createdTo", filter.createdTo());
		}
		String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);

		TypedQuery<Object[]> data = em.createQuery(SELECT + FROM + where + orderBy(pageable.getSort()), Object[].class);
		TypedQuery<Long> count = em.createQuery("select count(t)" + FROM + where, Long.class);
		params.forEach((name, value) -> {
			data.setParameter(name, value);
			count.setParameter(name, value);
		});
		data.setFirstResult((int) pageable.getOffset()).setMaxResults(pageable.getPageSize());
		List<AdminTransactionRow> rows = data.getResultList().stream().map(AdminTransactionRepository::row).toList();
		return new PageImpl<>(rows, pageable, count.getSingleResult());
	}

	/** One transaction of any tenant by its public id. */
	public Optional<AdminTransactionRow> findByPublicId(UUID publicId) {
		return em.createQuery(SELECT + FROM + " where t.publicId = :publicId", Object[].class)
				.setParameter("publicId", publicId).getResultList().stream().findFirst()
				.map(AdminTransactionRepository::row);
	}

	private static String orderBy(Sort sort) {
		List<String> orders = new ArrayList<>();
		for (Sort.Order order : sort) {
			if (!SORTABLE.contains(order.getProperty())) {
				throw new IllegalArgumentException("Not a sortable property: " + order.getProperty());
			}
			orders.add("t." + order.getProperty() + (order.isAscending() ? " asc" : " desc"));
		}
		return orders.isEmpty() ? " order by t.createdAt desc, t.id asc" : " order by " + String.join(", ", orders);
	}

	private static AdminTransactionRow row(Object[] r) {
		return new AdminTransactionRow((Long) r[0], (UUID) r[1], (UUID) r[2], (UUID) r[3], (String) r[4], (String) r[5],
				(String) r[6], (BigDecimal) r[7], (String) r[8], (String) r[9], (TransactionStatus) r[10], (String) r[11],
				((Number) r[12]).intValue() == 1, (Instant) r[13], (Instant) r[14], (BigDecimal) r[15]);
	}
}
