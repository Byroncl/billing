package com.kodicia.billing.transactions;

import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** A LINK-flow fake adapter (code {@link #CODE}); records whether a database transaction was active when it ran. */
class FakeLinkAdapter implements PaymentGatewayAdapter {

	static final String CODE = "FAKELINK";

	Function<InitiationRequest, InitiationResult> initiation = r -> new InitiationResult(
			"https://payp.page.link/fake", Instant.now().plus(Duration.ofHours(1)), null);
	Function<ChargeQuery, Optional<ChargeResult>> lookup = q -> Optional.empty();
	final List<InitiationRequest> initiations = new ArrayList<>();
	final List<Boolean> initiationTransactionActive = new ArrayList<>();
	final List<Boolean> queryTransactionActive = new ArrayList<>();
	final List<ChargeQuery> queries = new ArrayList<>();
	/** The limits this fake declares; null (the default) keeps the derived ones: no budget at all. */
	volatile GatewayRateLimits limits;
	/** Evaluated inside {@link #initiate}: lets a test observe the database at that moment. */
	volatile Runnable duringInitiation = () -> {
	};

	@Override
	public String code() {
		return CODE;
	}

	@Override
	public GatewayFlow flow() {
		return GatewayFlow.LINK;
	}

	@Override
	public ChargeResult charge(ChargeRequest request) {
		throw new UnsupportedOperationException();
	}

	@Override
	public InitiationResult initiate(InitiationRequest request) {
		initiations.add(request);
		initiationTransactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
		duringInitiation.run();
		return initiation.apply(request);
	}

	@Override
	public Optional<ChargeResult> queryStatus(ChargeQuery query) {
		queries.add(query);
		queryTransactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
		return lookup.apply(query);
	}

	@Override
	public GatewayRateLimits rateLimits() {
		GatewayRateLimits declared = limits;
		return declared != null ? declared : PaymentGatewayAdapter.super.rateLimits();
	}

	void reset() {
		limits = null;
		initiation = r -> new InitiationResult("https://payp.page.link/fake", Instant.now().plus(Duration.ofHours(1)),
				null);
		lookup = q -> Optional.empty();
		initiations.clear();
		initiationTransactionActive.clear();
		queryTransactionActive.clear();
		queries.clear();
		duringInitiation = () -> {
		};
	}

	@TestConfiguration
	static class Adapters {
		@Bean
		FakeLinkAdapter fakeLinkAdapter() {
			return new FakeLinkAdapter();
		}
	}
}
