package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.repository.AdminTransactionRow;
import com.kodicia.billing.transactions.service.TransactionViewService;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

/** The cross-tenant transaction list of the admin API. */
@Component
public class ListAdminTransactions {

	private final TransactionViewService views;

	public ListAdminTransactions(TransactionViewService views) {
		this.views = views;
	}

	public Page<AdminTransactionRow> execute(UUID tenantPublicId, TransactionFilter filter, Pageable pageable) {
		return views.adminList(tenantPublicId, filter, pageable);
	}
}
