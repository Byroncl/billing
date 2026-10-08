package com.kodicia.billing.transactions.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.regex.Pattern;
import org.hibernate.annotations.Immutable;

/**
 * One row of the append-only status history of a transaction. Immutable by construction: no setters, no public
 * constructor, {@link Immutable} so Hibernate never issues an UPDATE, and the repository offers no update or delete.
 *
 * <p>An event holds ONLY enum codes and a short fixed provider status (for example Payphone's statusCode as "3"): never a
 * secret, a token, a payment URL, card data or provider free text. Events are built by the recorder (through
 * {@link Transaction#transitionTo}) and nowhere else.
 */
@Entity
@Table(name = "transaction_events")
@Immutable
public class TransactionEvent {

	/** The provider status is kept only when it looks like a short code; anything else is dropped, never truncated. */
	private static final Pattern PROVIDER_STATUS = Pattern.compile("[A-Za-z0-9_.-]{1,40}");

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** Internal id of the transaction (plain value: no JPA relation, like the other references in this module). */
	@Column(name = "transaction_id", nullable = false, updatable = false)
	private Long transactionId;

	@Enumerated(EnumType.STRING)
	@Column(name = "from_status", length = 20, updatable = false)
	private TransactionStatus fromStatus;

	@Enumerated(EnumType.STRING)
	@Column(name = "to_status", nullable = false, length = 20, updatable = false)
	private TransactionStatus toStatus;

	@Enumerated(EnumType.STRING)
	@Column(name = "event_type", nullable = false, length = 40, updatable = false)
	private EventType eventType;

	@Enumerated(EnumType.STRING)
	@Column(name = "reason_code", length = 60, updatable = false)
	private ReasonCode reasonCode;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20, updatable = false)
	private Source source;

	@Column(name = "provider_status", length = 40, updatable = false)
	private String providerStatus;

	@Column(name = "occurred_at", nullable = false, updatable = false)
	private Instant occurredAt;

	protected TransactionEvent() {
	}

	private TransactionEvent(Long transactionId, TransactionStatus fromStatus, TransactionStatus toStatus,
			EventType eventType, ReasonCode reasonCode, Source source, String providerStatus, Instant occurredAt) {
		this.transactionId = transactionId;
		this.fromStatus = fromStatus;
		this.toStatus = toStatus;
		this.eventType = eventType;
		this.reasonCode = reasonCode;
		this.source = source;
		this.providerStatus = sanitize(providerStatus);
		this.occurredAt = occurredAt;
	}

	/** The creation event: no previous status, leads to PENDING. */
	public static TransactionEvent created(Long transactionId, Source source, Instant occurredAt) {
		return new TransactionEvent(transactionId, null, EventType.CREATED.toStatus(), EventType.CREATED, null, source, null,
				occurredAt);
	}

	/** A status change from {@code from}; the target status is the one {@code type} leads to. */
	public static TransactionEvent record(Long transactionId, TransactionStatus from, EventType type, ReasonCode reason,
			Source source, String providerStatus, Instant occurredAt) {
		return new TransactionEvent(transactionId, from, type.toStatus(), type, reason, source, providerStatus, occurredAt);
	}

	/**
	 * The status-neutral {@link EventType#PROVIDER_NOTIFIED}: the provider said something about the payment while the transaction
	 * was in {@code status}, and nothing changed (that status is both the from and the to status). The provider status is kept
	 * only when it is a short fixed code.
	 */
	public static TransactionEvent notified(Long transactionId, TransactionStatus status, Source source,
			String providerStatus, Instant occurredAt) {
		return new TransactionEvent(transactionId, status, status, EventType.PROVIDER_NOTIFIED, null, source, providerStatus,
				occurredAt);
	}

	/**
	 * One of the status-neutral refund events (REFUND_REQUESTED, REFUND_COMPLETED, REFUND_FAILED): a refund never changes the
	 * transaction status, so {@code status} (the status the transaction has) is both the from and the to status. The reason is the
	 * fixed refund reason or failure code, never free text.
	 *
	 * @throws IllegalArgumentException when {@code type} is not a refund event
	 */
	public static TransactionEvent refund(Long transactionId, TransactionStatus status, EventType type, ReasonCode reason,
			Source source, Instant occurredAt) {
		if (!type.isRefund()) {
			throw new IllegalArgumentException(type + " is not a refund event");
		}
		return new TransactionEvent(transactionId, status, status, type, reason, source, null, occurredAt);
	}

	/** The short code itself, or null when it is absent or is not a short fixed code (free text must never be stored). */
	static String sanitize(String providerStatus) {
		return providerStatus != null && PROVIDER_STATUS.matcher(providerStatus).matches() ? providerStatus : null;
	}

	public Long getId() {
		return id;
	}

	public Long getTransactionId() {
		return transactionId;
	}

	public TransactionStatus getFromStatus() {
		return fromStatus;
	}

	public TransactionStatus getToStatus() {
		return toStatus;
	}

	public EventType getEventType() {
		return eventType;
	}

	public ReasonCode getReasonCode() {
		return reasonCode;
	}

	public Source getSource() {
		return source;
	}

	public String getProviderStatus() {
		return providerStatus;
	}

	public Instant getOccurredAt() {
		return occurredAt;
	}
}
