package com.kodicia.billing.transactions;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCredentialsRule;
import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.ReversalRequest;
import com.kodicia.billing.transactions.adapter.ReversalResult;
import com.kodicia.billing.transactions.service.CapabilityGuard;
import com.kodicia.billing.transactions.service.GatewayResolver;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * TEST-ONLY third provider (BANKPAY) with a bank catalog, other currencies, another amount range and its own
 * credentials rule, registered next to Payphone and ACMEPAY through {@link Config}. Nothing in {@code src/main} knows
 * it: the capability sync, the tenant restrictions, the merchant endpoint, the widget features and the guard all work
 * for it through the shared code. {@link Probe} is a fake "optional operation" that uses the {@link CapabilityGuard}
 * with {@link Capability#PARTIAL_REFUND}, the way the refunds task will.
 */
final class BankPayProvider {

	static final String CODE = "BANKPAY";

	private BankPayProvider() {
	}

	static final class Adapter implements PaymentGatewayAdapter {

		@Override
		public String code() {
			return CODE;
		}

		@Override
		public GatewayFlow flow() {
			return GatewayFlow.LINK;
		}

		@Override
		public int clientReferenceLength() {
			return 10;
		}

		@Override
		public GatewayCapabilities capabilities() {
			return GatewayCapabilities.builder().currencies("USD", "EUR")
					.support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", 60, "ttlHoursMin", 1, "ttlHoursMax", 48))
					.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 120)).support(Capability.BANK_CATALOG)
					.support(Capability.PARTIAL_REFUND)
					.support(Capability.REVERSAL, Map.of("partial", true, "sameDayOnly", false))
					.minAmount(new BigDecimal("1.00")).maxAmount(new BigDecimal("5000.00")).build();
		}

		@Override
		public ChargeResult charge(ChargeRequest request) {
			throw new UnsupportedOperationException("BANKPAY is a LINK gateway");
		}

		@Override
		public InitiationResult initiate(InitiationRequest request) {
			return new InitiationResult("https://pay.bankpay.test/l/" + request.clientRef(),
					Instant.now().plus(Duration.ofHours(1)), null);
		}

		@Override
		public Optional<ChargeResult> queryStatus(ChargeQuery query) {
			return Optional.empty();
		}

		/** What {@link #reverse} answers; tests replace it (or make it throw: a thrown exception is a transient failure). */
		volatile Function<ReversalRequest, ReversalResult> reversal = r -> ReversalResult.completed();
		/** Every reversal the shared code asked of this provider, with whether a database transaction was active at the time. */
		final List<ReversalRequest> reversals = new CopyOnWriteArrayList<>();
		final List<Boolean> reversalTransactionActive = new CopyOnWriteArrayList<>();

		/**
		 * The refund layer is generic: this provider reverses through the SAME port as Payphone with other rules (partial amounts,
		 * no same-day limit, declared above) and no shared code knows it.
		 */
		@Override
		public ReversalResult reverse(ReversalRequest request) {
			reversals.add(request);
			reversalTransactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
			return reversal.apply(request);
		}

		void reset() {
			reversal = r -> ReversalResult.completed();
			reversals.clear();
			reversalTransactionActive.clear();
		}
	}

	/** BANKPAY needs a non-blank text {@code merchantCode}. */
	static final class CredentialsRule implements GatewayCredentialsRule {

		@Override
		public String gatewayCode() {
			return CODE;
		}

		@Override
		public void validate(Map<String, Object> credentials) {
			Object value = credentials == null ? null : credentials.get("merchantCode");
			if (!(value instanceof String text) || text.isBlank()) {
				throw new InvalidGatewayCredentialsException(CODE, "a non-blank text value for 'merchantCode'");
			}
		}
	}

	/** A fake optional operation (T33 will be the first real one) guarded by {@link Capability#PARTIAL_REFUND}. */
	@TestComponent
	@RestController
	@RequestMapping("/api/v1/merchant/_probe")
	static class Probe {

		private final GatewayResolver resolver;
		private final CapabilityGuard guard;

		Probe(GatewayResolver resolver, CapabilityGuard guard) {
			this.resolver = resolver;
			this.guard = guard;
		}

		@GetMapping("/partial-refund")
		Map<String, Object> partialRefund(@RequestParam String gatewayCode) {
			Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
			TenantGateway gateway = resolver.resolveUsable(tenantId, gatewayCode);
			guard.require(gateway, Capability.PARTIAL_REFUND);
			return Map.of("ok", true);
		}
	}

	@TestConfiguration
	static class Config {

		@Bean
		Adapter bankPayAdapter() {
			return new Adapter();
		}

		@Bean
		CredentialsRule bankPayCredentialsRule() {
			return new CredentialsRule();
		}

		@Bean
		Probe capabilityProbe(GatewayResolver resolver, CapabilityGuard guard) {
			return new Probe(resolver, guard);
		}
	}
}
