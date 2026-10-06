package com.kodicia.billing.transactions;

import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Fake adapter registered under {@link #CODE}; every test sets the behaviours it needs and calls {@link #reset()}. */
class FakeGatewayAdapter implements PaymentGatewayAdapter {

	static final String CODE = "FAKE";

	Function<ChargeRequest, ChargeResult> behaviour = r -> ChargeResult.approved("ref-1");
	Function<ChargeQuery, Optional<ChargeResult>> lookup = q -> Optional.empty();
	final List<ChargeRequest> calls = new ArrayList<>();
	final List<ChargeQuery> queries = new ArrayList<>();
	/** "query" / "charge" in the order the adapter was invoked. */
	final List<String> events = new ArrayList<>();
	/** Whether a database transaction was active at each adapter invocation. */
	final List<Boolean> transactionActive = new ArrayList<>();

	@Override
	public String code() {
		return CODE;
	}

	@Override
	public ChargeResult charge(ChargeRequest request) {
		calls.add(request);
		events.add("charge");
		transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
		return behaviour.apply(request);
	}

	@Override
	public Optional<ChargeResult> queryStatus(ChargeQuery query) {
		queries.add(query);
		events.add("query");
		transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
		return lookup.apply(query);
	}

	void reset() {
		behaviour = r -> ChargeResult.approved("ref-1");
		lookup = q -> Optional.empty();
		calls.clear();
		queries.clear();
		events.clear();
		transactionActive.clear();
	}

	@TestConfiguration
	static class Adapters {
		@Bean
		FakeGatewayAdapter fakeGatewayAdapter() {
			return new FakeGatewayAdapter();
		}
	}
}
