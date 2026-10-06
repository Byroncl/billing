package com.kodicia.billing.gateways.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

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
