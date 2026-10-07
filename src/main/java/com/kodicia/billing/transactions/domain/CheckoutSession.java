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

/** A short-lived payment intent created by a tenant's backend; the widget pays it with a one-time token. */
@Entity
@Table(name = "checkout_sessions")
public class CheckoutSession {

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

	@Column(name = "external_id", nullable = false, updatable = false, length = 100)
	private String externalId;

	@Column(nullable = false, updatable = false, precision = 12, scale = 2)
	private BigDecimal amount;

	@Column(length = 255, updatable = false)
	private String description;

	/** Free JSON object from the tenant; never interpreted by the platform. */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(updatable = false)
	private Map<String, Object> metadata;

	/** Internal id of the API key that created the session; null for sessions created before V15 (rejected by the widget). */
	@Column(name = "api_key_id", updatable = false)
	private Long apiKeyId;

	/** SHA-256 hex of the one-time token; the token itself is never stored. */
	@Column(name = "token_hash", nullable = false, unique = true, updatable = false, length = 64)
	private String tokenHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private CheckoutSessionStatus status;

	@Column(name = "expires_at", nullable = false, updatable = false)
	private Instant expiresAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** When the session became COMPLETED; null while not completed (and for rows completed before V10). */
	@Column(name = "completed_at")
	private Instant completedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected CheckoutSession() {
	}

	/**
	 * {@code apiKeyId} is the authenticated key that creates the session; it is what the widget public key is checked
	 * against.
	 *
	 * @throws IllegalArgumentException when {@code apiKeyId} is null (such a session would be rejected by the widget)
	 */
	public static CheckoutSession create(Long tenantId, Long apiKeyId, Long tenantGatewayId, String externalId,
			BigDecimal amount, String description, Map<String, Object> metadata, String tokenHash, Instant expiresAt,
			Instant now) {
		if (apiKeyId == null) {
			throw new IllegalArgumentException("A checkout session requires the apiKeyId that creates it");
		}
		CheckoutSession s = new CheckoutSession();
		s.publicId = UUID.randomUUID();
		s.tenantId = tenantId;
		s.tenantGatewayId = tenantGatewayId;
		s.apiKeyId = apiKeyId;
		s.externalId = externalId;
		s.amount = amount.setScale(2, RoundingMode.UNNECESSARY);
		s.description = description;
		s.metadata = metadata;
		s.tokenHash = tokenHash;
		s.status = CheckoutSessionStatus.OPEN;
		s.expiresAt = expiresAt;
		s.createdAt = now;
		s.updatedAt = now;
		return s;
	}

	public boolean isOpenAt(Instant now) {
		return status == CheckoutSessionStatus.OPEN && expiresAt.isAfter(now);
	}

	/** @throws IllegalStateException when the session is not OPEN */
	public void complete() {
		complete(Instant.now());
	}

	/** @throws IllegalStateException when the session is not OPEN */
	public void complete(Instant now) {
		if (status != CheckoutSessionStatus.OPEN) {
			throw new IllegalStateException("Only an OPEN session can be completed");
		}
		status = CheckoutSessionStatus.COMPLETED;
		completedAt = now;
		updatedAt = now;
	}

	public Instant getCompletedAt() {
		return completedAt;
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

	public Long getApiKeyId() {
		return apiKeyId;
	}

	public Long getTenantGatewayId() {
		return tenantGatewayId;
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

	public String getTokenHash() {
		return tokenHash;
	}

	public CheckoutSessionStatus getStatus() {
		return status;
	}

	public Instant getExpiresAt() {
		return expiresAt;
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

	/** Never prints the token hash. */
	@Override
	public String toString() {
		return "CheckoutSession[publicId=" + publicId + ", status=" + status + "]";
	}
}
