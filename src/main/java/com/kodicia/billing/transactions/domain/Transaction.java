package com.kodicia.billing.transactions.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A payment of exactly one checkout session; starts PENDING and moves through the status model of
 * {@link TransactionStatus} only through {@link #transitionTo}.
 */
@Entity
@Table(name = "transactions")
public class Transaction {

	static final int MAX_REFERENCE_LENGTH = 100;

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Internal id of the owning tenant (plain value: no JPA relation across modules). */
	@Column(name = "tenant_id", nullable = false, updatable = false)
	private Long tenantId;

	@Column(name = "tenant_gateway_id", nullable = false, updatable = false)
	private Long tenantGatewayId;

	@Column(name = "checkout_session_id", nullable = false, unique = true, updatable = false)
	private Long checkoutSessionId;

	@Column(name = "external_id", nullable = false, updatable = false, length = 100)
	private String externalId;

	@Column(nullable = false, updatable = false, precision = 12, scale = 2)
	private BigDecimal amount;

	/**
	 * The sum of the COMPLETED refunds (T35a), never above {@link #amount} (a CHECK as well). Changed only by {@link #addRefunded},
	 * which the refund settlement calls under the transaction's row lock, in the same database transaction as the refund's own
	 * completion. The status is never affected by a refund.
	 */
	@Column(name = "refunded_amount", nullable = false, precision = 12, scale = 2)
	private BigDecimal refundedAmount;

	@Column(length = 255, updatable = false)
	private String description;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(updatable = false)
	private Map<String, Object> metadata;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private TransactionStatus status;

	@Column(name = "gateway_reference", length = MAX_REFERENCE_LENGTH)
	private String gatewayReference;

	/** Short reference sent to link-based gateways (max 15 chars, unique); null for server-charged transactions. */
	@Column(name = "gateway_client_ref", length = 15, updatable = false)
	private String gatewayClientRef;

	/** Where the customer pays (link gateways); null until the link exists. */
	@Column(name = "payment_url", length = 500)
	private String paymentUrl;

	@Column(name = "payment_expires_at")
	private Instant paymentExpiresAt;

	/**
	 * Last on-demand status check. Written ONLY by the atomic conditional update in the repository (never by the
	 * entity), so a stale entity can never overwrite it and concurrent polls cannot both win.
	 */
	@Column(name = "last_checked_at", insertable = false, updatable = false)
	private Instant lastCheckedAt;

	/**
	 * The instant the payment link of a QUEUED transaction is due (the slot reserved for it in the link creation queue); null
	 * for a transaction that was never queued. Set only when the transaction is created ({@link #create}).
	 */
	@Column(name = "link_slot_at", updatable = false)
	private Instant linkSlotAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Transaction() {
	}

	/** Creates a PENDING transaction; {@code now} is the creation instant (used for monthly limits). */
	public static Transaction create(Long tenantId, Long tenantGatewayId, Long checkoutSessionId, String externalId,
			BigDecimal amount, String description, Map<String, Object> metadata, Instant now) {
		Transaction t = new Transaction();
		t.publicId = UUID.randomUUID();
		t.tenantId = tenantId;
		t.tenantGatewayId = tenantGatewayId;
		t.checkoutSessionId = checkoutSessionId;
		t.externalId = externalId;
		t.amount = amount.setScale(2, RoundingMode.UNNECESSARY);
		t.description = description;
		t.metadata = metadata;
		t.status = TransactionStatus.PENDING;
		t.refundedAmount = BigDecimal.ZERO.setScale(2);
		t.createdAt = now;
		t.updatedAt = now;
		return t;
	}

	/**
	 * Creates a PENDING transaction that waits for a slot of the link creation queue: like {@link #create} and it remembers the
	 * slot, the instant its payment link is due.
	 */
	public static Transaction create(Long tenantId, Long tenantGatewayId, Long checkoutSessionId, String externalId,
			BigDecimal amount, String description, Map<String, Object> metadata, Instant now, Instant linkSlotAt) {
		Transaction t = create(tenantId, tenantGatewayId, checkoutSessionId, externalId, amount, description, metadata,
				now);
		t.linkSlotAt = linkSlotAt;
		return t;
	}

	/**
	 * The ONE place a status changes. Moves to the status {@code type} leads to when the transition table allows it from
	 * the current one and returns the event that describes the change; when it does not (a final status never changes, and
	 * re-applying the same status is not a transition) NOTHING changes and the result is empty. The caller must persist the
	 * returned event in the same database transaction: the transaction recorder is the only caller. The reference is
	 * truncated to the column length and kept only when given.
	 */
	public Optional<TransactionEvent> transitionTo(EventType type, ReasonCode reason, Source source,
			String providerStatus, String reference, Instant now) {
		TransactionStatus from = this.status;
		// A status-neutral event (PROVIDER_NOTIFIED) is not a transition: it is written by the recorder alone and never moves anything.
		if (!type.changesStatus() || !from.canTransitionTo(type.toStatus())) {
			return Optional.empty();
		}
		this.status = type.toStatus();
		if (reference != null) {
			this.gatewayReference = reference.length() <= MAX_REFERENCE_LENGTH ? reference
					: reference.substring(0, MAX_REFERENCE_LENGTH);
		}
		this.updatedAt = now;
		return Optional.of(TransactionEvent.record(id, from, type, reason, source, providerStatus, now));
	}

	/**
	 * Counts a COMPLETED refund of {@code refund} in {@link #refundedAmount}. Not a status change: the status stays APPROVED. The
	 * caller (the refund settlement) holds the transaction's row lock, so two refunds can never both pass the ceiling.
	 *
	 * @throws IllegalStateException when the transaction is not APPROVED, the amount is not positive or has more than 2
	 *         decimals, or the total would exceed the transaction's amount
	 */
	public void addRefunded(BigDecimal refund, Instant now) {
		if (status != TransactionStatus.APPROVED || refund == null || refund.signum() <= 0 || refund.scale() > 2) {
			throw new IllegalStateException("A refund cannot be counted on this transaction");
		}
		BigDecimal total = refundedAmount.add(refund).setScale(2);
		if (total.compareTo(amount) > 0) {
			throw new IllegalStateException("The refunds would exceed the transaction amount");
		}
		this.refundedAmount = total;
		this.updatedAt = now;
	}

	/** Assigns the short gateway reference; only before the first save and only once. */
	public void assignGatewayClientRef(String ref) {
		if (this.gatewayClientRef != null) {
			throw new IllegalStateException("The gateway client reference is already assigned");
		}
		this.gatewayClientRef = ref;
	}

	/** Stores the payment link the customer must open and when it expires. */
	public void recordLink(String url, Instant expiresAt) {
		this.paymentUrl = url;
		this.paymentExpiresAt = expiresAt;
		this.updatedAt = Instant.now();
	}

	public String getGatewayClientRef() {
		return gatewayClientRef;
	}

	public String getPaymentUrl() {
		return paymentUrl;
	}

	public Instant getPaymentExpiresAt() {
		return paymentExpiresAt;
	}

	public Instant getLastCheckedAt() {
		return lastCheckedAt;
	}

	public Instant getLinkSlotAt() {
		return linkSlotAt;
	}

	public Long getId() {
		return id;
	}

	public UUID getPublicId() {
		return publicId;
	}

	public Long getTenantId() {
		return tenantId;
	}

	public Long getTenantGatewayId() {
		return tenantGatewayId;
	}

	public Long getCheckoutSessionId() {
		return checkoutSessionId;
	}

	public String getExternalId() {
		return externalId;
	}

	public BigDecimal getAmount() {
		return amount;
	}

	/** The sum of the COMPLETED refunds, at scale 2. */
	public BigDecimal getRefundedAmount() {
		return refundedAmount;
	}

	public String getDescription() {
		return description;
	}

	public Map<String, Object> getMetadata() {
		return metadata;
	}

	public TransactionStatus getStatus() {
		return status;
	}

	public String getGatewayReference() {
		return gatewayReference;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public Long getVersion() {
		return version;
	}
}
