package com.kodicia.billing.users.domain;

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
@Table(name = "users")
public class User {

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

	@Column(nullable = false, unique = true, length = 255)
	private String email;

	/** BCrypt hash; never exposed or logged. */
	@Column(name = "password_hash", nullable = false, length = 255)
	private String passwordHash;

	@Column(name = "first_name", nullable = false, length = 100)
	private String firstName;

	@Column(name = "last_name", nullable = false, length = 100)
	private String lastName;

	@Column(length = 30)
	private String phone;

	@Column(name = "profile_photo_url", length = 500)
	private String profilePhotoUrl;

	@Column(name = "is_active", nullable = false)
	private boolean active;

	/** Blocked by the platform; independent from {@code active}. */
	@Column(name = "is_blocked", nullable = false)
	private boolean blocked;

	@Column(name = "email_verified_at")
	private Instant emailVerifiedAt;

	@Column(name = "last_login_at")
	private Instant lastLoginAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected User() {
	}

	/** Creates a new active user; {@code passwordHash} must already be hashed. */
	public static User create(Long tenantId, String email, String passwordHash, String firstName, String lastName,
			String phone, String profilePhotoUrl) {
		User user = new User();
		user.publicId = UUID.randomUUID();
		user.tenantId = tenantId;
		user.email = email;
		user.passwordHash = passwordHash;
		user.firstName = firstName;
		user.lastName = lastName;
		user.phone = phone;
		user.profilePhotoUrl = profilePhotoUrl;
		user.active = true;
		user.createdAt = Instant.now();
		user.updatedAt = user.createdAt;
		return user;
	}

	/** Partial update: only non-null arguments are applied. */
	public void update(String newFirstName, String newLastName, String newPhone, String newProfilePhotoUrl,
			String newEmail) {
		if (newFirstName != null) {
			this.firstName = newFirstName;
		}
		if (newLastName != null) {
			this.lastName = newLastName;
		}
		if (newPhone != null) {
			this.phone = newPhone;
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

	public Long getTenantId() {
		return tenantId;
	}

	public String getEmail() {
		return email;
	}

	public String getPasswordHash() {
		return passwordHash;
	}

	public String getFirstName() {
		return firstName;
	}

	public String getLastName() {
		return lastName;
	}

	public String getPhone() {
		return phone;
	}

	public String getProfilePhotoUrl() {
		return profilePhotoUrl;
	}

	public boolean isActive() {
		return active;
	}

	public boolean isBlocked() {
		return blocked;
	}

	public Instant getEmailVerifiedAt() {
		return emailVerifiedAt;
	}

	public Instant getLastLoginAt() {
		return lastLoginAt;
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
