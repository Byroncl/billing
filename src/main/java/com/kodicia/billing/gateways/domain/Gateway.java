package com.kodicia.billing.gateways.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Platform-wide catalog entry of a payment gateway managed by Kodicia. */
@Entity
@Table(name = "gateways")
public class Gateway {

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** Application-assigned identifier; the only id exposed in the API. */
	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Stable unique identifier (e.g. STRIPE); immutable after creation. */
	@Column(nullable = false, unique = true, updatable = false, length = 50)
	private String code;

	@Column(nullable = false, length = 100)
	private String name;

	@Column(length = 500)
	private String description;

	@Column(name = "is_active", nullable = false)
	private boolean active;

	/**
	 * MIRROR of the adapter's capability document (see {@link GatewayCapabilities#toDocument()}), written by the
	 * startup sync and never through the API; null when no adapter exists for this gateway ("unknown").
	 */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "capabilities")
	private Map<String, Object> capabilities;

	/** When the mirror was last written by the sync; null while it was never written. */
	@Column(name = "capabilities_synced_at")
	private Instant capabilitiesSyncedAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Gateway() {
	}

	/** Creates a new active catalog gateway. */
	public static Gateway create(String code, String name, String description) {
		Gateway gateway = new Gateway();
		gateway.publicId = UUID.randomUUID();
		gateway.code = code;
		gateway.name = name;
		gateway.description = description;
		gateway.active = true;
		gateway.createdAt = Instant.now();
		gateway.updatedAt = gateway.createdAt;
		return gateway;
	}

	/** Partial update: only non-null arguments are applied. The code is immutable. */
	public void update(String newName, String newDescription) {
		if (newName != null) {
			this.name = newName;
		}
		if (newDescription != null) {
			this.description = newDescription;
		}
		touch();
	}

	/** Idempotent: returns true only when the state changed (no-op leaves updatedAt untouched). */
	public boolean activate() {
		return setActive(true);
	}

	public boolean deactivate() {
		return setActive(false);
	}

	private boolean setActive(boolean value) {
		if (this.active == value) {
			return false;
		}
		this.active = value;
		touch();
		return true;
	}

	private void touch() {
		this.updatedAt = Instant.now();
	}

	/**
	 * The mirrored capability document, empty when none is stored or the stored one cannot be read (it is then treated
	 * as unknown rather than failing the request).
	 */
	public Optional<GatewayCapabilities> capabilities() {
		if (capabilities == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(GatewayCapabilities.fromDocument(capabilities));
		}
		catch (IllegalArgumentException | ArithmeticException e) {
			return Optional.empty();
		}
	}

	/** Whether a mirror document is stored at all (readable or not). */
	public boolean hasStoredCapabilities() {
		return capabilities != null;
	}

	/** Used by the startup sync only; deliberately leaves {@code updatedAt} alone (the catalog data did not change). */
	public void replaceCapabilities(GatewayCapabilities document, Instant syncedAt) {
		this.capabilities = document.toStoredDocument();
		this.capabilitiesSyncedAt = syncedAt;
	}

	/** Used by the startup sync when no adapter exists any more: the mirror must not claim anything. */
	public void clearCapabilities(Instant syncedAt) {
		this.capabilities = null;
		this.capabilitiesSyncedAt = syncedAt;
	}

	public Long getId() {
		return id;
	}

	public UUID getPublicId() {
		return publicId;
	}

	public String getCode() {
		return code;
	}

	public String getName() {
		return name;
	}

	public String getDescription() {
		return description;
	}

	public boolean isActive() {
		return active;
	}

	public Instant getCapabilitiesSyncedAt() {
		return capabilitiesSyncedAt;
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
