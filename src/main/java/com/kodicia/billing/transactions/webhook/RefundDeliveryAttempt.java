package com.kodicia.billing.transactions.webhook;

import java.time.Instant;
import java.util.UUID;

/**
 * One refund webhook delivery attempt as handed to the {@link RefundWebhookDeliveryLog}. The component list is closed on purpose:
 * there is no place for a URL, a header, a body, a signature, a secret or anything the receiver said.
 *
 * @param refundId the refund whose final status the event reports
 * @param eventId the stable {@code Kodicia-Event-Id}
 * @param eventType {@code refund.completed} or {@code refund.failed}
 * @param outcome what happened
 * @param httpStatus the status line of the answer, only when the receiver answered
 * @param durationMs how long the attempt took on our side
 * @param occurredAt when the attempt ended
 */
public record RefundDeliveryAttempt(Long refundId, UUID eventId, String eventType, DeliveryOutcome outcome,
		Integer httpStatus, long durationMs, Instant occurredAt) {
}
