package com.kodicia.billing.configurations.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/** Per-tenant settings (one row per tenant, created lazily on first PUT). */
@Entity
@Table(name = "tenant_settings")
public class TenantSettings {

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Internal id of the owning tenant (plain value: no JPA relation across modules). */
	@Column(name = "tenant_id", nullable = false, unique = true, updatable = false)
	private Long tenantId;

	@Column(name = "webhook_url", length = 500)
	private String webhookUrl;

	@Column(name = "notification_email")
	private String notificationEmail;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected TenantSettings() {
	}

	public static TenantSettings create(Long tenantId) {
		TenantSettings s = new TenantSettings();
		s.publicId = UUID.randomUUID();
		s.tenantId = tenantId;
		s.createdAt = Instant.now();
		s.updatedAt = s.createdAt;
		return s;
	}

	/** Full replacement: a null value clears the field. */
	public void replace(String webhookUrl, String notificationEmail) {
		this.webhookUrl = webhookUrl;
		this.notificationEmail = notificationEmail;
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

	public String getWebhookUrl() {
		return webhookUrl;
	}

	public String getNotificationEmail() {
		return notificationEmail;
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
