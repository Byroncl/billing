package com.kodicia.billing.transactions.adapter;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Resolves the registered {@link PaymentGatewayAdapter} by gateway code. */
@Component
public class PaymentGatewayRegistry {

	private final Map<String, PaymentGatewayAdapter> byCode = new HashMap<>();

	public PaymentGatewayRegistry(List<PaymentGatewayAdapter> adapters) {
		for (PaymentGatewayAdapter adapter : adapters) {
			if (byCode.putIfAbsent(adapter.code(), adapter) != null) {
				throw new IllegalStateException("Duplicate payment gateway adapter for code " + adapter.code());
			}
		}
	}

	public Optional<PaymentGatewayAdapter> find(String code) {
		return Optional.ofNullable(byCode.get(code));
	}

	/** Every registered adapter, ordered by code. */
	public Collection<PaymentGatewayAdapter> adapters() {
		return byCode.values().stream().sorted(Comparator.comparing(PaymentGatewayAdapter::code)).toList();
	}
}
