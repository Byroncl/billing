package com.kodicia.billing.transactions.usecase;

import com.kodicia.billing.transactions.service.PaymentService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetTransaction {

	private final PaymentService service;

	public GetTransaction(PaymentService service) {
		this.service = service;
	}

	public PaymentService.Detail execute(Long tenantId, UUID publicId) {
		return service.get(tenantId, publicId);
	}
}
