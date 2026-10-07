package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.service.TransactionViewService;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** One transaction of any tenant with its timeline, for the admin API. */
@Component
public class GetAdminTransaction {

	private final TransactionViewService views;

	public GetAdminTransaction(TransactionViewService views) {
		this.views = views;
	}

	public TransactionViewService.AdminDetail execute(UUID publicId) {
		return views.adminDetail(publicId);
	}
}
