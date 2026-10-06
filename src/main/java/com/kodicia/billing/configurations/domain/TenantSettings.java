package com.kodicia.billing.configurations.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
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

	/** AES-GCM ciphertext of the webhook signing secret; null when none is configured. Never exposed. */
	@Column(name = "webhook_secret_encrypted", length = 500)
	private String webhookSecretEncrypted;

	/** Normalized browser origins allowed on the widget API (see {@link AllowedOrigins}); empty means none. */
	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "tenant_settings_allowed_origins", joinColumns = @JoinColumn(name = "tenant_settings_id"))
	@Column(name = "origin", nullable = false, length = 255)
	private Set<String> allowedOrigins = new HashSet<>();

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

	/** Full replacement that also clears the allowed origins. */
	public void replace(String webhookUrl, String notificationEmail) {
		replace(webhookUrl, notificationEmail, null);
	}

	/**
	 * Full replacement: a null value clears the field; null or empty origins clear the allowlist. Origins are
	 * validated and normalized before anything is modified.
	 *
	 * @throws InvalidAllowedOriginException if any origin is invalid
	 */
	public void replace(String webhookUrl, String notificationEmail, Collection<String> origins) {
		Set<String> normalized = AllowedOrigins.normalize(origins);
		this.webhookUrl = webhookUrl;
		this.notificationEmail = notificationEmail;
		this.allowedOrigins.clear();
		this.allowedOrigins.addAll(normalized);
		this.updatedAt = Instant.now();
	}

	/** Stores the already-encrypted signing secret (generate or rotate). {@link #replace} never touches it. */
	public void rotateWebhookSecret(String encryptedSecret) {
		this.webhookSecretEncrypted = encryptedSecret;
		this.updatedAt = Instant.now();
	}

	public boolean isWebhookSecretConfigured() {
		return webhookSecretEncrypted != null;
	}

	/** The ciphertext, for the delivery handler only: never put it in a response. */
	public String getWebhookSecretEncrypted() {
		return webhookSecretEncrypted;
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

	/** Sorted, unmodifiable view of the normalized origin allowlist. */
	public Set<String> getAllowedOrigins() {
		return Collections.unmodifiableSet(new TreeSet<>(allowedOrigins));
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
