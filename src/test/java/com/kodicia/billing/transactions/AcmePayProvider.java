package com.kodicia.billing.transactions;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.service.GatewayCredentialsRule;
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
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * TEST-ONLY second payment provider, registered next to Payphone through {@link Config}. Everything a real provider
 * needs is declared here (adapter, credentials rule, reference length, rate limits); nothing in {@code src/main} knows
 * about it. If supporting it ever required editing shared code, that edit would be a leak.
 */
final class AcmePayProvider {

	static final String CODE = "ACMEPAY";
	static final int REFERENCE_LENGTH = 12;
	static final Duration ON_DEMAND_INTERVAL = Duration.ofSeconds(30);
	static final GatewayRateLimits LIMITS = new GatewayRateLimits(7, 9, ON_DEMAND_INTERVAL);

	private AcmePayProvider() {
	}

	static final class Adapter implements PaymentGatewayAdapter {

		Function<ChargeQuery, Optional<ChargeResult>> lookup = q -> Optional.empty();
		final List<InitiationRequest> initiations = new ArrayList<>();
		final List<ChargeQuery> queries = new ArrayList<>();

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
			return REFERENCE_LENGTH;
		}

		@Override
		public GatewayRateLimits rateLimits() {
			return LIMITS;
		}

		@Override
		public ChargeResult charge(ChargeRequest request) {
			throw new UnsupportedOperationException("ACMEPAY is a LINK gateway");
		}

		@Override
		public InitiationResult initiate(InitiationRequest request) {
			initiations.add(request);
			return new InitiationResult("https://pay.acmepay.test/l/" + request.clientRef(),
					Instant.now().plus(Duration.ofHours(1)), null);
		}

		@Override
		public Optional<ChargeResult> queryStatus(ChargeQuery query) {
			queries.add(query);
			return lookup.apply(query);
		}

		void reset() {
			lookup = q -> Optional.empty();
			initiations.clear();
			queries.clear();
		}
	}

	/** ACMEPAY needs a non-blank text {@code apiKey}. */
	static final class CredentialsRule implements GatewayCredentialsRule {

		@Override
		public String gatewayCode() {
			return CODE;
		}

		@Override
		public void validate(Map<String, Object> credentials) {
			Object value = credentials == null ? null : credentials.get("apiKey");
			if (!(value instanceof String text) || text.isBlank()) {
				throw new InvalidGatewayCredentialsException(CODE, "a non-blank text value for 'apiKey'");
			}
		}
	}

	@TestConfiguration
	static class Config {

		@Bean
		Adapter acmePayAdapter() {
			return new Adapter();
		}

		@Bean
		CredentialsRule acmePayCredentialsRule() {
			return new CredentialsRule();
		}
	}
}
