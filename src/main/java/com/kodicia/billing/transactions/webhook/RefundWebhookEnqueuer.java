package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.domain.Refund;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Queues the REFUND_WEBHOOK job of a refund that just reached a final status (COMPLETED or FAILED). Joins the caller's database
 * transaction (the settlement's), so the job exists if and only if the settlement commits. The payload only fixes the event identity
 * (id, type, creation time); the body is rebuilt from the refund at send time. The refund is the aggregate, so the unique
 * (type, aggregate) key keeps it to one webhook per refund and a refund never competes with its transaction's own WEBHOOK job.
 */
@Component
public class RefundWebhookEnqueuer {

	private final OutboxService outbox;
	private final WebhookProperties properties;
	private final Clock clock;

	public RefundWebhookEnqueuer(OutboxService outbox, WebhookProperties properties, Clock clock) {
		this.outbox = outbox;
		this.properties = properties;
		this.clock = clock;
	}

	/** No-op for a refund that is not final. */
	@Transactional
	public void enqueueFor(Refund refund) {
		String type = WebhookEvent.typeFor(refund.getStatus()).orElse(null);
		if (type == null) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("eventId", UUID.randomUUID().toString());
		payload.put("type", type);
		payload.put("createdAt", clock.instant().toString());
		outbox.enqueue(RefundWebhookJobHandler.TYPE, refund.getId(), payload, properties.maxAttempts());
	}
}
