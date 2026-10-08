package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.configurations.domain.BillingConstants;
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
import com.kodicia.billing.transactions.webhook.SignedWebhookPoster.Attempt;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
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
 * reason, a log line or an exception message. The delivery itself is {@link SignedWebhookPoster}, shared with the refund
 * webhooks.
 */
@Component
public class WebhookJobHandler implements OutboxJobHandler {

	public static final String TYPE = "WEBHOOK";

	static final String USER_AGENT = "Kodicia-Webhooks/1";
	/** Sent as {@code true} only when the delivery log already shows an attempt of the same event. */
	public static final String REDELIVERY_HEADER = "Kodicia-Redelivery";

	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final SignedWebhookPoster poster;
	private final Clock clock;
	private final WebhookDeliveryLog deliveryLog;
	private final JsonMapper json = JsonMapper.builder().build();

	public WebhookJobHandler(TransactionRepository transactions, TenantSettingsRepository settings,
			GatewayResolver gateways, CredentialsCipher cipher, HostResolver resolver, WebhookSender sender,
			WebhookProperties properties, Clock clock, WebhookDeliveryLog deliveryLog) {
		this.transactions = transactions;
		this.gateways = gateways;
		this.poster = new SignedWebhookPoster(settings, cipher, resolver, sender, properties, clock);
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
		KodiciaMetrics.webhookDelivery(SignedWebhookPoster.metricResult(attempt.job()));
		record(job, attempt, started);
		return attempt.job();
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
		return poster.post(transaction.getTenantId(), (String) eventId,
				() -> body((String) eventId, (String) eventType, (String) createdAt, transaction),
				() -> previousAttemptLogged(transaction.getId()));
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
