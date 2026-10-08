package com.kodicia.billing.transactions.payphone;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.ReversalRequest;
import com.kodicia.billing.transactions.adapter.ReversalResult;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Payphone (Ecuador) through its PAYMENT LINK API. The backend creates the link with the tenant's credentials (the token
 * never reaches a browser), the customer pays on Payphone's own page opened in a new window, and the result is learned
 * ONLY by querying Payphone server to server (the link does not call back). Nothing the browser says is trusted.
 *
 * <p>Amounts: Payphone wants integer cents whose components sum to {@code amount}. The whole amount is sent as
 * {@code amountWithoutTax}; {@code amountWithTax}, {@code tax}, {@code service} and {@code tip} are 0 (the tax breakdown
 * is the tenant's business concern).
 */
@Component
public class PayphoneGatewayAdapter implements PaymentGatewayAdapter {

	public static final String CODE = "PAYPHONE";
	/** The last path segment of the notification URL: Payphone requires the method to be named {@code NotificacionPago}. */
	public static final String NOTIFICATION_PATH_SUFFIX = "NotificacionPago";

	/** The reversal window of the public documentation: the day of the transaction until 20:00, Ecuador time. UNVERIFIED live. */
	static final String REVERSAL_CUTOFF = "20:00";
	static final String REVERSAL_ZONE = "America/Guayaquil";

	private static final int MAX_REFERENCE_CHARS = 100;
	private static final String DEFAULT_REFERENCE = "Pago";
	/** The fixed provider statuses kept in the history: Payphone statusCode 3 (approved) and 2 (canceled). */
	private static final String STATUS_APPROVED = "3";
	private static final String STATUS_CANCELED = "2";

	private final PayphoneApi api;
	private final PayphoneProperties properties;
	private final LinkUrlPolicy urlPolicy;
	private final Clock clock;

	public PayphoneGatewayAdapter(PayphoneApi api, PayphoneProperties properties, Clock clock) {
		this.api = api;
		this.properties = properties;
		this.urlPolicy = new LinkUrlPolicy(properties.linkHosts());
		this.clock = clock;
	}

	@Override
	public String code() {
		return CODE;
	}

	@Override
	public GatewayFlow flow() {
		return GatewayFlow.LINK;
	}

	@Override
	public Duration linkTtl() {
		return properties.linkTtl();
	}

	/** The stored reference stays {@link ClientRefs#LENGTH} (14) characters: one below Payphone's 15-char limit. */
	@Override
	public int clientReferenceLength() {
		return ClientRefs.LENGTH;
	}

	/**
	 * What Payphone declares, and ONLY what the code does today: payment links (limits from the properties, TTL 1 to
	 * 24 hours), the status lookup by client reference and the external notification (only approvals are notified, and the
	 * notification URL ends in {@value #NOTIFICATION_PATH_SUFFIX}) and the reversal (T35a): the whole amount only ({@code partial}
	 * false: the public documentation names no partial reversal), only the same day as the transaction and until 20:00 Ecuador time
	 * ({@code sameDayOnly}, {@code cutoffLocalTime}, {@code zone}). The reversal is UNVERIFIED against the real service until a live
	 * check is made: it is declared from the public documentation and tested only against a fake server. Payphone has no bank catalog.
	 * Currency USD; the smallest payable amount is one cent and no maximum is enforced here (the tenant limits apply on top).
	 */
	@Override
	public GatewayCapabilities capabilities() {
		return GatewayCapabilities.builder().currencies("USD")
				.support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", properties.linksPerMinute(), "ttlHoursMin",
						PayphoneProperties.MIN_LINK_TTL_HOURS, "ttlHoursMax", PayphoneProperties.MAX_LINK_TTL_HOURS))
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", properties.statusPerMinute()))
				.support(Capability.EXTERNAL_NOTIFICATION,
						Map.of("approvalsOnly", true, "pathSuffix", NOTIFICATION_PATH_SUFFIX))
				.support(Capability.REVERSAL, Map.of("partial", false, "sameDayOnly", true, "cutoffLocalTime",
						REVERSAL_CUTOFF, "zone", REVERSAL_ZONE))
				.minAmount(new BigDecimal("0.01")).build();
	}

	/**
	 * Reverses the sale through {@code POST /api/Reverse/Client} with the stored short client reference and the tenant's own token
	 * (the shared code only calls this when the tenant's effective capabilities include REVERSAL and has already refused partial
	 * amounts and a closed window). A payment without a client reference cannot be located by Payphone: NOT_SUPPORTED, nothing sent.
	 * A refusal of the provider (HTTP 4xx, {@code false}, an {@code errorCode}) is REJECTED and final; 429, timeouts, 5xx and unreadable
	 * answers throw {@link PayphoneException} (transient: the job retries). UNVERIFIED against the real service.
	 */
	@Override
	public ReversalResult reverse(ReversalRequest request) {
		if (request.gatewayClientRef() == null) {
			return ReversalResult.notSupported();
		}
		PayphoneCredentials credentials = PayphoneCredentials.parse(request.credentials());
		return api.reverseByClientRef(credentials.token(), request.gatewayClientRef()) ? ReversalResult.completed()
				: ReversalResult.rejected();
	}

	/**
	 * Derived from {@link #capabilities()}; the on-demand interval and the maximum queue wait (a queue policy, not part of the
	 * capability document) are the Payphone properties.
	 */
	@Override
	public GatewayRateLimits rateLimits() {
		return GatewayRateLimits.from(capabilities(), properties.onDemandInterval(), properties.maxQueueWait());
	}

	/**
	 * HTTP 429 from Payphone (a {@link PayphoneException} flagged by the client) is the provider's rate limit: transient for the
	 * shared code. The shared {@link com.kodicia.billing.transactions.adapter.ProviderRateLimitedException} is recognized too.
	 */
	@Override
	public boolean isRateLimited(RuntimeException failure) {
		return PaymentGatewayAdapter.super.isRateLimited(failure)
				|| (failure instanceof PayphoneException p && p.isRateLimited());
	}

	/** Payphone links are not charged by the server: this adapter only supports the LINK flow. */
	@Override
	public ChargeResult charge(ChargeRequest request) {
		throw new UnsupportedOperationException("Payphone is a LINK gateway: payments are made on its page");
	}

	@Override
	public InitiationResult initiate(InitiationRequest request) {
		PayphoneCredentials credentials = PayphoneCredentials.parse(request.credentials());
		long cents = toCents(request.amount());
		PayphoneApi.LinkRequest body = new PayphoneApi.LinkRequest(cents, cents, 0, 0, 0, 0,
				request.currency() == null ? "USD" : request.currency(), reference(request.description()),
				request.clientRef(), credentials.storeId(), "txn:" + request.transactionPublicId(), true,
				properties.linkTtlHours(), false);
		String url = urlPolicy.require(api.createLink(credentials.token(), body));
		return new InitiationResult(url, Instant.now(clock).plus(properties.linkTtl()), null);
	}

	/**
	 * Looks the sale up by the client ref carried in {@link ChargeQuery#idempotencyKey()}. Approved (statusCode 3) maps
	 * to APPROVED with Payphone's transaction id, canceled (2) to CANCELED (never DECLINED: Payphone does not tell a customer
	 * cancellation from a bank rejection); pending (1), unknown or not found is empty ("keep waiting"). The provider status
	 * kept in the history is the fixed code "3" or "2", never Payphone text. Errors throw {@link PayphoneException} and never mean a result.
	 */
	@Override
	public Optional<ChargeResult> queryStatus(ChargeQuery query) {
		PayphoneCredentials credentials = PayphoneCredentials.parse(query.credentials());
		Optional<PayphoneApi.SaleStatus> sale = api.findByClientRef(credentials.token(), query.idempotencyKey());
		return sale.flatMap(PayphoneGatewayAdapter::map);
	}

	private static Optional<ChargeResult> map(PayphoneApi.SaleStatus sale) {
		Integer code = sale.statusCode();
		String text = sale.transactionStatus() == null ? "" : sale.transactionStatus().toLowerCase(Locale.ROOT);
		boolean approved = code != null ? code == 3 : text.equals("approved");
		boolean canceled = code != null ? code == 2
				: text.equals("canceled") || text.equals("cancelled") || text.equals("declined") || text.equals("rejected");
		if (approved) {
			return Optional.of(ChargeResult.approved(sale.transactionId(), STATUS_APPROVED));
		}
		if (canceled) {
			// Payphone's "Canceled" does not separate a customer cancellation from a bank rejection, so it is reported as
			// CANCELED and DECLINED is never produced until a live test shows a field that tells them apart.
			return Optional.of(ChargeResult.canceled(sale.transactionId(), STATUS_CANCELED));
		}
		return Optional.empty();
	}

	/** Exact conversion to integer cents; a sub-cent or non-positive amount is rejected before any call. */
	static long toCents(BigDecimal amount) {
		if (amount == null || amount.signum() <= 0) {
			throw new PayphoneException("The amount is not payable");
		}
		try {
			return amount.movePointRight(2).setScale(0, java.math.RoundingMode.UNNECESSARY).longValueExact();
		}
		catch (ArithmeticException e) {
			throw new PayphoneException("The amount has more than 2 decimals");
		}
	}

	/** The description cut to 100 chars (never splitting a surrogate pair), or "Pago" when there is none. */
	static String reference(String description) {
		if (description == null || description.isBlank()) {
			return DEFAULT_REFERENCE;
		}
		String text = description.strip();
		if (text.length() <= MAX_REFERENCE_CHARS) {
			return text;
		}
		int end = MAX_REFERENCE_CHARS;
		if (Character.isHighSurrogate(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(0, end);
	}

	@Override
	public String toString() {
		return "PayphoneGatewayAdapter[" + properties.baseUrl() + "]";
	}
}
