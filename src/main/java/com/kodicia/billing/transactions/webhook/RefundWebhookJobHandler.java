package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.webhook.SignedWebhookPoster.Attempt;
import java.math.RoundingMode;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers the signed {@code refund.completed} / {@code refund.failed} webhook of a refund that reached a final status (job type
 * {@value #TYPE}, the refund is the aggregate). The delivery is exactly the one of the transaction webhooks
 * ({@link SignedWebhookPoster}: the tenant's URL and secret, the SSRF policy with the host pinned, the signature, the
 * {@code Kodicia-Event-Id} that stays the same on every attempt), only the body differs. Runs outside any database transaction.
 *
 * <p>No refund and not final (or the status does not match the event) => SKIPPED (nothing logged). Every other decision is one row of
 * the refund delivery log ({@code refund_webhook_deliveries}, V32; a separate table because the transaction log is bound to a
 * transaction) and is counted by the shared delivery metric. The unsigned {@code Kodicia-Redelivery: true} hint is set whenever
 * the log already holds an earlier attempt of the refund (a redelivery resets the job's own attempt counter, so the log is the memory).
 * The failure code in the body is the refund's fixed code, never provider text.
 */
@Component
public class RefundWebhookJobHandler implements OutboxJobHandler {

	public static final String TYPE = "REFUND_WEBHOOK";

	private final RefundRepository refunds;
	private final TransactionRepository transactions;
	private final SignedWebhookPoster poster;
	private final RefundWebhookDeliveryLog deliveryLog;
	private final Clock clock;
	private final JsonMapper json = JsonMapper.builder().build();

	public RefundWebhookJobHandler(RefundRepository refunds, TransactionRepository transactions,
			TenantSettingsRepository settings, CredentialsCipher cipher, HostResolver resolver, WebhookSender sender,
			WebhookProperties properties, Clock clock,
			RefundWebhookDeliveryLog deliveryLog) {
		this.refunds = refunds;
		this.transactions = transactions;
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
			deliveryLog.record(new RefundDeliveryAttempt(job.getAggregateId(), UUID.fromString((String) payload.get("eventId")),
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
				|| !WebhookEvent.REFUND_TYPES.contains(eventType)) {
			return Attempt.unlogged(JobOutcome.skipped());
		}
		Refund refund = refunds.findById(job.getAggregateId()).orElse(null);
		if (refund == null || !refund.getStatus().isFinal()
				|| !WebhookEvent.typeFor(refund.getStatus()).map(eventType::equals).orElse(false)) {
			return Attempt.unlogged(JobOutcome.skipped());
		}
		Transaction transaction = transactions.findById(refund.getTransactionId()).orElse(null);
		if (transaction == null) {
			return Attempt.unlogged(JobOutcome.skipped());
		}
		return poster.post(refund.getTenantId(), (String) eventId,
				() -> body((String) eventId, (String) eventType, (String) createdAt, refund, transaction),
				() -> previousAttemptLogged(refund.getId()));
	}

	/** Whether the delivery log already holds an attempt of this event. A log that cannot answer counts as "no". */
	private boolean previousAttemptLogged(Long refundId) {
		try {
			return deliveryLog.hasPreviousAttempt(refundId);
		}
		catch (RuntimeException e) {
			return false;
		}
	}

	/** The exact bytes that are signed and sent. Public ids and fixed codes only: no internal ids, no secrets, no URLs. */
	private byte[] body(String eventId, String eventType, String createdAt, Refund refund, Transaction transaction) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("refundId", refund.getPublicId().toString());
		data.put("transactionId", transaction.getPublicId().toString());
		data.put("amount", refund.getAmount().setScale(2, RoundingMode.HALF_UP).toPlainString());
		data.put("currency", BillingConstants.CURRENCY);
		data.put("status", refund.getStatus().name());
		data.put("failureCode", refund.getStatus() == RefundStatus.FAILED ? refund.getFailureCode().name() : null);
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", eventId);
		event.put("type", eventType);
		event.put("createdAt", Instant.parse(createdAt).toString());
		event.put("data", data);
		return json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8);
	}

	/** Intentionally nothing: a dead webhook never changes the refund. */
	@Override
	public void onExhausted(OutboxJob job) {
	}
}
