package com.kodicia.billing.tenants.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tenants")
public class Tenant {

	/** Internal surrogate key (FK target for other modules). Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** Application-assigned identifier; the only id exposed in the API. */
	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	@Column(nullable = false, length = 150)
	private String name;

	@Column(nullable = false, unique = true, length = 100)
	private String slug;

	@Column(columnDefinition = "text")
	private String description;

	@Column(name = "profile_photo_url", length = 500)
	private String profilePhotoUrl;

	@Column(nullable = false, unique = true, length = 255)
	private String email;

	@Column(name = "is_active", nullable = false)
	private boolean active;

	/** Blocked by the platform (compliance/fraud); independent from {@code active}. */
	@Column(name = "is_blocked", nullable = false)
	private boolean blocked;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Tenant() {
	}

	/** Creates a new active tenant with an application-assigned public id. */
	public static Tenant create(String name, String slug, String description, String profilePhotoUrl, String email) {
		Tenant tenant = new Tenant();
		tenant.publicId = UUID.randomUUID();
		tenant.name = name;
		tenant.slug = slug;
		tenant.description = description;
		tenant.profilePhotoUrl = profilePhotoUrl;
		tenant.email = email;
		tenant.active = true;
		tenant.createdAt = Instant.now();
		tenant.updatedAt = tenant.createdAt;
		return tenant;
	}

	/** Partial update: only non-null arguments are applied. */
	public void update(String newName, String newDescription, String newProfilePhotoUrl, String newEmail) {
		if (newName != null) {
			this.name = newName;
		}
		if (newDescription != null) {
			this.description = newDescription;
		}
		if (newProfilePhotoUrl != null) {
			this.profilePhotoUrl = newProfilePhotoUrl;
		}
		if (newEmail != null) {
			this.email = newEmail;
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

	public boolean block() {
		return setBlocked(true);
	}

	public boolean unblock() {
		return setBlocked(false);
	}

	private boolean setActive(boolean value) {
		if (this.active == value) {
			return false;
		}
		this.active = value;
		touch();
		return true;
	}

	private boolean setBlocked(boolean value) {
		if (this.blocked == value) {
			return false;
		}
		this.blocked = value;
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

	public String getName() {
		return name;
	}

	public String getSlug() {
		return slug;
	}

	public String getDescription() {
		return description;
	}

	public String getProfilePhotoUrl() {
		return profilePhotoUrl;
	}

	public String getEmail() {
		return email;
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

	public boolean isBlocked() {
		return blocked;
	}

	public Long getVersion() {
		return version;
	}
}
