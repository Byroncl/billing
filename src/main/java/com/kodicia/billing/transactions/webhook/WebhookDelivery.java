package com.kodicia.billing.transactions.webhook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * One row of the append-only webhook delivery log: a delivery attempt of the event {@code eventId} of a transaction. Never
 * holds a URL, header, body, signature or secret (there is no column for them). Immutable: it is inserted once and only
 * the retention clean-up removes it.
 */
@Entity
@Immutable
@Table(name = "webhook_deliveries")
public class WebhookDelivery {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "transaction_id", nullable = false, updatable = false)
	private Long transactionId;

	@Column(name = "event_id", nullable = false, updatable = false)
	private UUID eventId;

	@Column(name = "event_type", nullable = false, updatable = false, length = 30)
	private String eventType;

	@Column(name = "attempt_no", nullable = false, updatable = false)
	private int attemptNo;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false, length = 25)
	private DeliveryOutcome outcome;

	@Column(name = "http_status", updatable = false)
	private Integer httpStatus;

	@Column(name = "duration_ms", nullable = false, updatable = false)
	private int durationMs;

	@Column(name = "occurred_at", nullable = false, updatable = false)
	private Instant occurredAt;

	protected WebhookDelivery() {
	}

	public static WebhookDelivery create(Long transactionId, UUID eventId, String eventType, int attemptNo,
			DeliveryOutcome outcome, Integer httpStatus, int durationMs, Instant occurredAt) {
		WebhookDelivery delivery = new WebhookDelivery();
		delivery.transactionId = transactionId;
		delivery.eventId = eventId;
		delivery.eventType = eventType;
		delivery.attemptNo = attemptNo;
		delivery.outcome = outcome;
		delivery.httpStatus = httpStatus;
		delivery.durationMs = durationMs;
		delivery.occurredAt = occurredAt;
		return delivery;
	}

	public Long getId() {
		return id;
	}

	public Long getTransactionId() {
		return transactionId;
	}

	public UUID getEventId() {
		return eventId;
	}

	public String getEventType() {
		return eventType;
	}

	public int getAttemptNo() {
		return attemptNo;
	}

	public DeliveryOutcome getOutcome() {
		return outcome;
	}

	public Integer getHttpStatus() {
		return httpStatus;
	}

	public int getDurationMs() {
		return durationMs;
	}

	public Instant getOccurredAt() {
		return occurredAt;
	}
}
