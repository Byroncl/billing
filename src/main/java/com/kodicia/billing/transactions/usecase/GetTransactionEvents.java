package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.service.TransactionViewService;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The status timeline of one of the tenant's transactions. */
@Component
public class GetTransactionEvents {

	private final TransactionViewService views;

	public GetTransactionEvents(TransactionViewService views) {
		this.views = views;
	}

	public TransactionViewService.Timeline execute(Long tenantId, UUID publicId) {
		return views.events(tenantId, publicId);
	}
}
