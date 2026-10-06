package com.kodicia.billing.configurations.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

/** Per-tenant transaction limits in USD (one row per tenant, created lazily). A null limit means "not configured". */
@Entity
@Table(name = "tenant_limits")
public class TenantLimits {

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Internal id of the owning tenant (plain value: no JPA relation across modules). */
	@Column(name = "tenant_id", nullable = false, unique = true, updatable = false)
	private Long tenantId;

	@Column(name = "max_transaction_amount", precision = 12, scale = 2)
	private BigDecimal maxTransactionAmount;

	@Column(name = "monthly_transaction_count_limit")
	private Integer monthlyTransactionCountLimit;

	@Column(name = "monthly_transaction_amount_limit", precision = 14, scale = 2)
	private BigDecimal monthlyTransactionAmountLimit;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected TenantLimits() {
	}

	public static TenantLimits create(Long tenantId) {
		TenantLimits l = new TenantLimits();
		l.publicId = UUID.randomUUID();
		l.tenantId = tenantId;
		l.createdAt = Instant.now();
		l.updatedAt = l.createdAt;
		return l;
	}

	/**
	 * Full replacement (null clears). Amounts must be {@code > 0} with at most two decimals and are normalized to
	 * scale 2; the count must be {@code >= 1}; when both amounts are set, the single-transaction maximum must not
	 * exceed the monthly amount. On violation nothing is modified.
	 */
	public void replace(BigDecimal maxTransactionAmount, Integer monthlyTransactionCountLimit,
			BigDecimal monthlyTransactionAmountLimit) {
		BigDecimal max = normalize("maxTransactionAmount", maxTransactionAmount);
		BigDecimal monthly = normalize("monthlyTransactionAmountLimit", monthlyTransactionAmountLimit);
		if (monthlyTransactionCountLimit != null && monthlyTransactionCountLimit < 1) {
			throw new InvalidLimitsException("monthlyTransactionCountLimit must be at least 1");
		}
		if (max != null && monthly != null && max.compareTo(monthly) > 0) {
			throw new InvalidLimitsException("maxTransactionAmount must not exceed monthlyTransactionAmountLimit");
		}
		this.maxTransactionAmount = max;
		this.monthlyTransactionCountLimit = monthlyTransactionCountLimit;
		this.monthlyTransactionAmountLimit = monthly;
		this.updatedAt = Instant.now();
	}

	private static BigDecimal normalize(String field, BigDecimal value) {
		if (value == null) {
			return null;
		}
		if (value.signum() <= 0) {
			throw new InvalidLimitsException(field + " must be greater than 0");
		}
		if (value.stripTrailingZeros().scale() > 2) {
			throw new InvalidLimitsException(field + " must have at most 2 decimal places");
		}
		return value.setScale(2, RoundingMode.UNNECESSARY);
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

	public BigDecimal getMaxTransactionAmount() {
		return maxTransactionAmount;
	}

	public Integer getMonthlyTransactionCountLimit() {
		return monthlyTransactionCountLimit;
	}

	public BigDecimal getMonthlyTransactionAmountLimit() {
		return monthlyTransactionAmountLimit;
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
