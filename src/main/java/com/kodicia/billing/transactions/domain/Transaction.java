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
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A payment of exactly one checkout session; starts PENDING and is settled by the gateway adapter result. */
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
		t.createdAt = now;
		t.updatedAt = now;
		return t;
	}

	/** Settles the transaction; the reference is truncated to the column length. */
	public void applyResult(TransactionStatus newStatus, String reference) {
		this.status = newStatus;
		this.gatewayReference = reference == null || reference.length() <= MAX_REFERENCE_LENGTH ? reference
				: reference.substring(0, MAX_REFERENCE_LENGTH);
		this.updatedAt = Instant.now();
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
