package com.kodicia.billing.transactions.service;

import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.repository.AdminTransactionRepository;
import com.kodicia.billing.transactions.repository.AdminTransactionRow;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only views over the transaction history: the merchant timeline of one transaction and the cross-tenant admin list and
 * detail. Each call runs a fixed number of statements whatever the amount of data.
 */
@Service
public class TransactionViewService {

	private final TransactionRepository transactions;
	private final TransactionEventRepository events;
	private final AdminTransactionRepository admin;

	public TransactionViewService(TransactionRepository transactions, TransactionEventRepository events,
			AdminTransactionRepository admin) {
		this.transactions = transactions;
		this.events = events;
		this.admin = admin;
	}

	/** A transaction's public id with its events, oldest first. */
	public record Timeline(UUID transactionPublicId, List<TransactionEvent> events) {
	}

	/** An admin row with its events. */
	public record AdminDetail(AdminTransactionRow row, List<TransactionEvent> events) {
	}

	/**
	 * The timeline of one transaction of the tenant: two statements.
	 *
	 * @throws TransactionNotFoundException when it does not exist or belongs to another tenant
	 */
	@Transactional(readOnly = true)
	public Timeline events(Long tenantId, UUID publicId) {
		Transaction t = transactions.findByPublicIdAndTenantId(publicId, tenantId)
				.orElseThrow(TransactionNotFoundException::new);
		return new Timeline(t.getPublicId(), events.findByTransactionIdOrderByOccurredAtAscIdAsc(t.getId()));
	}

	/**
	 * A page of transactions of every tenant (or of one): the data statement and the count statement, plus the tenant lookup
	 * when {@code tenantPublicId} is given.
	 *
	 * @throws TenantNotFoundException for an unknown {@code tenantPublicId}
	 */
	@Transactional(readOnly = true)
	public Page<AdminTransactionRow> adminList(UUID tenantPublicId, TransactionFilter filter, Pageable pageable) {
		Long tenantId = null;
		if (tenantPublicId != null) {
			tenantId = admin.findTenantId(tenantPublicId).orElseThrow(() -> new TenantNotFoundException(tenantPublicId));
		}
		return admin.search(tenantId, filter, pageable);
	}

	/**
	 * One transaction of any tenant with its timeline: two statements.
	 *
	 * @throws TransactionNotFoundException for an unknown id
	 */
	@Transactional(readOnly = true)
	public AdminDetail adminDetail(UUID publicId) {
		AdminTransactionRow row = admin.findByPublicId(publicId).orElseThrow(TransactionNotFoundException::new);
		return new AdminDetail(row, events.findByTransactionIdOrderByOccurredAtAscIdAsc(row.internalId()));
	}
}
