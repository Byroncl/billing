package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.service.GatewayResolver;
import java.math.RoundingMode;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers the signed webhook of a transaction that reached a final status. Runs outside any database
 * transaction (the worker calls it that way); every repository read is its own short transaction and the HTTP
 * port is never called inside one.
 *
 * <p>Order of decisions: no transaction / not final / no URL / no secret / unacceptable stored URL => SKIPPED
 * (never sent unsigned, never retried forever). Otherwise the host is resolved ONCE, every resolved address must
 * pass the SSRF policy, and the request goes to the validated address (pinning). Outcomes: 2xx DONE; anything
 * else RETRY with a fixed reason ({@code HTTP_503}, {@code TIMEOUT}, {@code CONNECTION_ERROR},
 * {@code BLOCKED_ADDRESS}, {@code SECRET_UNAVAILABLE}); the outbox applies backoff and ends DEAD when the attempts
 * run out, with no effect on the transaction. The URL, the secret and anything the receiver says never reach a
 * reason, a log line or an exception message.
 */
@Component
public class WebhookJobHandler implements OutboxJobHandler {

	public static final String TYPE = "WEBHOOK";

	static final String USER_AGENT = "Kodicia-Webhooks/1";
	/** Sent as {@code true} only when the delivery log already shows an attempt of the same event. */
	public static final String REDELIVERY_HEADER = "Kodicia-Redelivery";
	private static final int MAX_ADDRESSES_TRIED = 3;

	private final TransactionRepository transactions;
	private final TenantSettingsRepository settings;
	private final GatewayResolver gateways;
	private final CredentialsCipher cipher;
	private final HostResolver resolver;
	private final WebhookSender sender;
	private final WebhookProperties properties;
	private final Clock clock;
	private final WebhookDeliveryLog deliveryLog;
	private final JsonMapper json = JsonMapper.builder().build();

	public WebhookJobHandler(TransactionRepository transactions, TenantSettingsRepository settings,
			GatewayResolver gateways, CredentialsCipher cipher, HostResolver resolver, WebhookSender sender,
			WebhookProperties properties, Clock clock, WebhookDeliveryLog deliveryLog) {
		this.transactions = transactions;
		this.settings = settings;
		this.gateways = gateways;
		this.cipher = cipher;
		this.resolver = resolver;
		this.sender = sender;
		this.properties = properties;
		this.clock = clock;
		this.deliveryLog = deliveryLog;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		long started = System.nanoTime();
		Attempt attempt = deliver(job);
		KodiciaMetrics.webhookDelivery(metricResult(attempt.job()));
		record(job, attempt, started);
		return attempt.job();
	}

	/**
	 * What one attempt decided: the outcome for the outbox and what the delivery log records ({@code logged} null = nothing:
	 * the job has no event to report, e.g. the transaction is not final).
	 */
	private record Attempt(JobOutcome job, DeliveryOutcome logged, Integer httpStatus) {

		static Attempt unlogged(JobOutcome job) {
			return new Attempt(job, null, null);
		}

		static Attempt of(JobOutcome job, DeliveryOutcome logged) {
			return new Attempt(job, logged, null);
		}
	}

	/** One log entry per attempt, in its own short transaction. Nothing that goes wrong here may reach the delivery. */
	private void record(OutboxJob job, Attempt attempt, long startedNanos) {
		if (attempt.logged() == null) {
			return;
		}
		try {
			Map<String, Object> payload = job.getPayload();
			Integer status = attempt.httpStatus() != null && attempt.httpStatus() >= 100 && attempt.httpStatus() <= 599
					? attempt.httpStatus() : null;
			deliveryLog.record(new DeliveryAttempt(job.getAggregateId(), UUID.fromString((String) payload.get("eventId")),
					(String) payload.get("type"), attempt.logged(), status,
					Duration.ofNanos(System.nanoTime() - startedNanos).toMillis(), clock.instant()));
		}
		catch (RuntimeException e) {
			// Deliberately nothing: a failure to log is not a failure of the delivery, and the message could hold a value.
		}
	}

	/** The bounded metric label of an outcome (never the reason text of a tenant-facing failure). */
	private static String metricResult(JobOutcome outcome) {
		if (outcome.kind() == JobOutcome.Kind.DONE) {
			return "ok";
		}
		String reason = outcome.reason();
		if (outcome.kind() == JobOutcome.Kind.SKIPPED || reason == null) {
			return "skipped";
		}
		return switch (reason) {
			case "TIMEOUT" -> "timeout";
			case "BLOCKED_ADDRESS" -> "blocked_address";
			case "CONNECTION_ERROR", "SECRET_UNAVAILABLE" -> "connection_error";
			default -> "http_error";
		};
	}

	private Attempt deliver(OutboxJob job) {
		Map<String, Object> payload = job.getPayload();
		Object eventId = payload == null ? null : payload.get("eventId");
		Object eventType = payload == null ? null : payload.get("type");
		Object createdAt = payload == null ? null : payload.get("createdAt");
		if (!(eventId instanceof String) || !(createdAt instanceof String) || !(eventType instanceof String)
				|| !WebhookEvent.TYPES.contains(eventType)) {
			return Attempt.unlogged(JobOutcome.skipped());
		}
		Transaction transaction = transactions.findById(job.getAggregateId()).orElse(null);
		if (transaction == null || !transaction.getStatus().isFinal()) {
			return Attempt.unlogged(JobOutcome.skipped());
		}
		TenantSettings tenantSettings = settings.findByTenantId(transaction.getTenantId()).orElse(null);
		if (tenantSettings == null || tenantSettings.getWebhookUrl() == null) {
			return Attempt.of(JobOutcome.skipped(), DeliveryOutcome.SKIPPED_NO_URL);
		}
		if (!tenantSettings.isWebhookSecretConfigured()) {
			return Attempt.of(JobOutcome.skipped(), DeliveryOutcome.SKIPPED_NO_SECRET);
		}
		WebhookTarget target;
		try {
			target = WebhookTarget.parse(tenantSettings.getWebhookUrl());
		}
		catch (InvalidWebhookUrlException e) {
			return Attempt.of(JobOutcome.skipped(), DeliveryOutcome.SKIPPED_NO_URL);
		}
		String secret;
		try {
			secret = cipher.decrypt(tenantSettings.getWebhookSecretEncrypted());
		}
		catch (RuntimeException e) {
			return Attempt.of(JobOutcome.retry("SECRET_UNAVAILABLE"), DeliveryOutcome.SECRET_UNAVAILABLE);
		}

		List<InetAddress> addresses;
		try {
			addresses = resolver.resolve(target.host());
		}
		catch (UnknownHostException | RuntimeException e) {
			return Attempt.of(JobOutcome.retry("CONNECTION_ERROR"), DeliveryOutcome.CONNECTION_ERROR);
		}
		if (addresses == null || addresses.isEmpty()) {
			return Attempt.of(JobOutcome.retry("CONNECTION_ERROR"), DeliveryOutcome.CONNECTION_ERROR);
		}
		if (!properties.allowPrivateAddresses() && AddressPolicy.anyBlocked(addresses)) {
			return Attempt.of(JobOutcome.retry("BLOCKED_ADDRESS"), DeliveryOutcome.BLOCKED_ADDRESS);
		}

		byte[] body = body((String) eventId, (String) eventType, (String) createdAt, transaction);
		long timestamp = clock.instant().getEpochSecond();
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Content-Type", "application/json");
		headers.put("User-Agent", USER_AGENT);
		headers.put("Kodicia-Event-Id", (String) eventId);
		if (previousAttemptLogged(transaction.getId())) {
			// Not signed (the signature covers the body): a hint that the receiver may already have seen this event. It is
			// also set on an automatic retry after a failed attempt, because the log shows that attempt.
			headers.put(REDELIVERY_HEADER, "true");
		}
		headers.put("Kodicia-Signature", WebhookSigner.header(secret, timestamp, body));

		WebhookSendResult result = WebhookSendResult.connectionError();
		for (int i = 0; i < Math.min(addresses.size(), MAX_ADDRESSES_TRIED); i++) {
			result = send(new WebhookRequest(target, addresses.get(i), headers, body));
			if (result.kind() != WebhookSendResult.Kind.CONNECTION_ERROR) {
				break;
			}
		}
		return attempt(result);
	}

	/** Whether the delivery log already holds an attempt of this event. A log that cannot answer counts as "no". */
	private boolean previousAttemptLogged(Long transactionId) {
		try {
			return deliveryLog.hasPreviousAttempt(transactionId);
		}
		catch (RuntimeException e) {
			return false;
		}
	}

	private WebhookSendResult send(WebhookRequest request) {
		try {
			WebhookSendResult result = sender.send(request);
			return result == null ? WebhookSendResult.connectionError() : result;
		}
		catch (RuntimeException e) {
			// Only a fixed reason is kept: the message may hold the URL or the secret.
			return WebhookSendResult.connectionError();
		}
	}

	private static Attempt attempt(WebhookSendResult result) {
		return switch (result.kind()) {
			case TIMEOUT -> Attempt.of(JobOutcome.retry("TIMEOUT"), DeliveryOutcome.TIMEOUT);
			case CONNECTION_ERROR -> Attempt.of(JobOutcome.retry("CONNECTION_ERROR"), DeliveryOutcome.CONNECTION_ERROR);
			case RESPONSE -> result.status() >= 200 && result.status() <= 299
					? new Attempt(JobOutcome.done(), DeliveryOutcome.OK, result.status())
					: new Attempt(JobOutcome.retry("HTTP_" + result.status()), DeliveryOutcome.HTTP_ERROR, result.status());
		};
	}

	/** The exact bytes that are signed and sent. Public ids and business data only: no internal ids, no secrets. */
	private byte[] body(String eventId, String eventType, String createdAt, Transaction t) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("transactionId", t.getPublicId().toString());
		data.put("externalId", t.getExternalId());
		data.put("amount", t.getAmount().setScale(2, RoundingMode.HALF_UP).toPlainString());
		data.put("currency", BillingConstants.CURRENCY);
		data.put("status", t.getStatus().name());
		data.put("gatewayCode", gatewayCode(t));
		data.put("gatewayReference", t.getGatewayReference());
		data.put("metadata", t.getMetadata() == null ? Map.of() : t.getMetadata());
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", eventId);
		event.put("type", eventType);
		event.put("createdAt", Instant.parse(createdAt).toString());
		event.put("data", data);
		return json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8);
	}

	private String gatewayCode(Transaction t) {
		TenantGateway gateway = gateways.byIds(Set.of(t.getTenantGatewayId())).get(t.getTenantGatewayId());
		return gateway == null ? null : gateway.getGateway().getCode();
	}

	/** Intentionally nothing: a dead webhook never changes the transaction. */
	@Override
	public void onExhausted(OutboxJob job) {
	}
}
