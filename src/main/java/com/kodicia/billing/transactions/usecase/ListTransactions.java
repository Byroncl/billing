package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.service.PaymentService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListTransactions {

	private final PaymentService service;

	public ListTransactions(PaymentService service) {
		this.service = service;
	}

	public Page<PaymentService.Detail> execute(Long tenantId, TransactionFilter filter, Pageable pageable) {
		return service.search(tenantId, filter, pageable);
	}
}
