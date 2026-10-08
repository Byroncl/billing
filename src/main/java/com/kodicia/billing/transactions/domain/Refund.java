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
import java.util.UUID;

/**
 * A request to give money back for an APPROVED transaction, executed through the gateway's reversal. The transaction status never
 * changes; the refund has its own small life ({@link RefundStatus}) and the transaction counts the COMPLETED ones in
 * {@code refunded_amount}. Holds only fixed codes (no requester free text, no provider text, no secret). Its status changes only
 * through {@link #markProcessing}, {@link #complete} and {@link #fail}, each from a non-final state only, so a result can never be
 * applied twice.
 */
@Entity
@Table(name = "refunds")
public class Refund {

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Internal id of the owning tenant (a plain value, copied from the transaction: tenant-scoped reads need no join). */
	@Column(name = "tenant_id", nullable = false, updatable = false)
	private Long tenantId;

	/** Internal id of the refunded transaction (plain value: no JPA relation, like the other references in this module). */
	@Column(name = "transaction_id", nullable = false, updatable = false)
	private Long transactionId;

	@Column(nullable = false, updatable = false, precision = 12, scale = 2)
	private BigDecimal amount;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 15)
	private RefundStatus status;

	@Enumerated(EnumType.STRING)
	@Column(name = "reason_code", nullable = false, updatable = false, length = 20)
	private RefundReason reasonCode;

	/** Set exactly when the refund is FAILED. */
	@Enumerated(EnumType.STRING)
	@Column(name = "failure_code", length = 25)
	private RefundFailureCode failureCode;

	@Enumerated(EnumType.STRING)
	@Column(name = "requested_by_kind", nullable = false, updatable = false, length = 15)
	private RequesterKind requestedByKind;

	/** Id of the API key or platform user that asked (a plain value, see {@link RequesterKind}). */
	@Column(name = "requested_by_id", nullable = false, updatable = false)
	private Long requestedById;

	/** The requester's {@code Idempotency-Key}, unique per requester; null when none was sent. */
	@Column(name = "idempotency_key", updatable = false, length = 128)
	private String idempotencyKey;

	/** Canonical hash of the request that carried {@link #idempotencyKey}; set together with it. */
	@Column(name = "request_hash", updatable = false, length = 64)
	private String requestHash;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Refund() {
	}

	/**
	 * A REQUESTED refund. {@code amount} must already be positive with at most 2 decimals (the service validates); it is stored at
	 * scale 2. The idempotency key and its request hash are both given or both null.
	 */
	public static Refund request(Long tenantId, Long transactionId, BigDecimal amount, RefundReason reason,
			RequesterKind requestedByKind, Long requestedById, String idempotencyKey, String requestHash, Instant now) {
		if ((idempotencyKey == null) != (requestHash == null)) {
			throw new IllegalArgumentException("The idempotency key and the request hash go together");
		}
		Refund r = new Refund();
		r.publicId = UUID.randomUUID();
		r.tenantId = tenantId;
		r.transactionId = transactionId;
		r.amount = amount.setScale(2, RoundingMode.UNNECESSARY);
		r.status = RefundStatus.REQUESTED;
		r.reasonCode = reason;
		r.requestedByKind = requestedByKind;
		r.requestedById = requestedById;
		r.idempotencyKey = idempotencyKey;
		r.requestHash = requestHash;
		r.createdAt = now;
		r.updatedAt = now;
		return r;
	}

	/**
	 * REQUESTED to PROCESSING: a worker took the refund and is about to call the provider.
	 *
	 * @return true when it moved; false when it was already PROCESSING or is final (nothing changes)
	 */
	public boolean markProcessing(Instant now) {
		if (status != RefundStatus.REQUESTED) {
			return false;
		}
		this.status = RefundStatus.PROCESSING;
		this.updatedAt = now;
		return true;
	}

	/**
	 * To COMPLETED, from REQUESTED or PROCESSING only.
	 *
	 * @return true when applied; false when the refund was already final (nothing changes)
	 */
	public boolean complete(Instant now) {
		if (status.isFinal()) {
			return false;
		}
		this.status = RefundStatus.COMPLETED;
		this.updatedAt = now;
		return true;
	}

	/**
	 * To FAILED with its fixed code, from REQUESTED or PROCESSING only.
	 *
	 * @return true when applied; false when the refund was already final (nothing changes)
	 */
	public boolean fail(RefundFailureCode code, Instant now) {
		if (status.isFinal()) {
			return false;
		}
		this.status = RefundStatus.FAILED;
		this.failureCode = code;
		this.updatedAt = now;
		return true;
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

	public Long getTransactionId() {
		return transactionId;
	}

	public BigDecimal getAmount() {
		return amount;
	}

	public RefundStatus getStatus() {
		return status;
	}

	public RefundReason getReasonCode() {
		return reasonCode;
	}

	public RefundFailureCode getFailureCode() {
		return failureCode;
	}

	public RequesterKind getRequestedByKind() {
		return requestedByKind;
	}

	public Long getRequestedById() {
		return requestedById;
	}

	public String getIdempotencyKey() {
		return idempotencyKey;
	}

	public String getRequestHash() {
		return requestHash;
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

	/** Deliberately omits the idempotency key and the request hash. */
	@Override
	public String toString() {
		return "Refund[publicId=" + publicId + ", status=" + status + "]";
	}
}
