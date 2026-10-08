package com.kodicia.billing.transactions.webhook;

import java.time.Instant;
import java.util.UUID;

/**
 * One delivery attempt as handed to the {@link WebhookDeliveryLog}. The component list is closed on purpose: there is no
 * place for a URL, a header, a body, a signature, a secret or anything the receiver said.
 *
 * @param transactionId the transaction whose final status the event reports
 * @param eventId the stable {@code Kodicia-Event-Id}
 * @param eventType {@code transaction.approved|declined|canceled|expired|failed}
 * @param outcome what happened
 * @param httpStatus the status line of the answer, only when the receiver answered
 * @param durationMs how long the attempt took on our side
 * @param occurredAt when the attempt ended
 */
public record DeliveryAttempt(Long transactionId, UUID eventId, String eventType, DeliveryOutcome outcome,
		Integer httpStatus, long durationMs, Instant occurredAt) {
}
