package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.domain.Transaction;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Queues the WEBHOOK job for a transaction that just reached a final status (approved, declined, canceled, expired or failed). Joins the caller's database
 * transaction, so the job exists if and only if the status change commits. The payload only fixes the event
 * identity (id, type, creation time); the body is rebuilt from the transaction at send time.
 */
@Component
public class WebhookEnqueuer {

	private final OutboxService outbox;
	private final WebhookProperties properties;
	private final Clock clock;

	public WebhookEnqueuer(OutboxService outbox, WebhookProperties properties, Clock clock) {
		this.outbox = outbox;
		this.properties = properties;
		this.clock = clock;
	}

	/** No-op for an in-flight transaction. The unique (type, aggregate) key keeps it to one webhook per transaction. */
	@Transactional
	public void enqueueFor(Transaction transaction) {
		String type = WebhookEvent.typeFor(transaction.getStatus()).orElse(null);
		if (type == null) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("eventId", UUID.randomUUID().toString());
		payload.put("type", type);
		payload.put("createdAt", clock.instant().toString());
		outbox.enqueue(WebhookJobHandler.TYPE, transaction.getId(), payload, properties.maxAttempts());
	}
}
