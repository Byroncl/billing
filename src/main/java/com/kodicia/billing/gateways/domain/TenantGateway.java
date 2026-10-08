package com.kodicia.billing.gateways.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A catalog gateway enabled for one tenant, with that tenant's encrypted credentials. */
@Entity
@Table(name = "tenant_gateways")
public class TenantGateway {

	/** The column length of the notification key. */
	public static final int MAX_NOTIFICATION_KEY_LENGTH = 64;

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** Application-assigned identifier; the only id exposed in the API. */
	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Internal id of the owning tenant (plain value: no JPA relation across modules). */
	@Column(name = "tenant_id", nullable = false, updatable = false)
	private Long tenantId;

	@ManyToOne(fetch = FetchType.EAGER, optional = false)
	@JoinColumn(name = "gateway_id", nullable = false, updatable = false)
	private Gateway gateway;

	/** AES-256-GCM ciphertext (base64, IV prepended); never exposed or logged. */
	@Column(name = "credentials_encrypted", nullable = false, columnDefinition = "text")
	private String credentialsEncrypted;

	@Column(name = "is_enabled", nullable = false)
	private boolean enabled;

	/**
	 * Names of {@link Capability} values this tenant switched OFF for the gateway (a tenant can only restrict, never
	 * add); stored as a JSON array in vocabulary order, null when nothing is disabled.
	 */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "disabled_capabilities")
	private List<String> disabledCapabilities;

	/**
	 * The random key in the public notification URL of a provider that calls us (null until generated). An identifier of this
	 * tenant gateway, not proof of authenticity; unique, rotated by the platform API, never exposed by the merchant API.
	 */
	@Column(name = "notification_key", length = MAX_NOTIFICATION_KEY_LENGTH)
	private String notificationKey;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected TenantGateway() {
	}

	/** Creates an enabled entry; {@code credentialsEncrypted} must already be encrypted. */
	public static TenantGateway create(Long tenantId, Gateway gateway, String credentialsEncrypted) {
		TenantGateway tg = new TenantGateway();
		tg.publicId = UUID.randomUUID();
		tg.tenantId = tenantId;
		tg.gateway = gateway;
		tg.credentialsEncrypted = credentialsEncrypted;
		tg.enabled = true;
		tg.createdAt = Instant.now();
		tg.updatedAt = tg.createdAt;
		return tg;
	}

	/** Replaces the stored (already encrypted) credentials. */
	public void replaceCredentials(String newCredentialsEncrypted) {
		this.credentialsEncrypted = newCredentialsEncrypted;
		touch();
	}

	/** Idempotent: returns true only when the state changed (no-op leaves updatedAt untouched). */
	public boolean enable() {
		return setEnabled(true);
	}

	public boolean disable() {
		return setEnabled(false);
	}

	private boolean setEnabled(boolean value) {
		if (this.enabled == value) {
			return false;
		}
		this.enabled = value;
		touch();
		return true;
	}

	private void touch() {
		this.updatedAt = Instant.now();
	}

	/** The capabilities this tenant disabled; names that are no longer in the vocabulary are ignored. */
	public Set<Capability> disabledCapabilities() {
		Set<Capability> result = EnumSet.noneOf(Capability.class);
		if (disabledCapabilities != null) {
			for (String name : disabledCapabilities) {
				try {
					result.add(Capability.valueOf(name));
				}
				catch (IllegalArgumentException e) {
					// A retired name restricts nothing.
				}
			}
		}
		return result;
	}

	/** Replaces the whole restriction set; returns true only when it changed (no-op leaves updatedAt untouched). */
	public boolean replaceDisabledCapabilities(Collection<Capability> capabilities) {
		Set<Capability> wanted = EnumSet.noneOf(Capability.class);
		wanted.addAll(capabilities);
		if (wanted.equals(disabledCapabilities())) {
			return false;
		}
		this.disabledCapabilities = wanted.isEmpty() ? null : new ArrayList<>(wanted.stream().map(Capability::name).toList());
		touch();
		return true;
	}

	/**
	 * What this tenant effectively has on the gateway: the mirrored document minus the disabled capabilities; empty
	 * when the gateway has no document (no adapter), so nothing is ever claimed for it.
	 */
	public Optional<GatewayCapabilities> effectiveCapabilities() {
		return gateway.capabilities().map(document -> document.without(disabledCapabilities()));
	}

	/**
	 * Sets the endpoint key (the first one or its replacement): the old key stops identifying this gateway at once. The caller
	 * generates it ({@link com.kodicia.billing.gateways.service.NotificationKeys}); only its shape is checked here.
	 */
	public void rotateNotificationKey(String key) {
		if (key == null || key.isBlank() || key.length() > MAX_NOTIFICATION_KEY_LENGTH) {
			throw new IllegalArgumentException("Invalid notification key");
		}
		this.notificationKey = key;
		touch();
	}

	/** Never printed by {@link #toString()}. */
	public String getNotificationKey() {
		return notificationKey;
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

	public Gateway getGateway() {
		return gateway;
	}

	public String getCredentialsEncrypted() {
		return credentialsEncrypted;
	}

	public boolean isEnabled() {
		return enabled;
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

	/** Never prints the credentials. */
	@Override
	public String toString() {
		return "TenantGateway[publicId=" + publicId + ", enabled=" + enabled + "]";
	}
}
