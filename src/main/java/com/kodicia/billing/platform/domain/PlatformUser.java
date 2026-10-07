package com.kodicia.billing.platform.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/** A Kodicia staff account. Separate from the tenants' users; every active one currently has full admin access. */
@Entity
@Table(name = "platform_users")
public class PlatformUser {

	/** Internal surrogate key. Never exposed in the API. */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** Application-assigned identifier; the only id exposed in the API and the {@code sub} of the access token. */
	@Column(name = "public_id", nullable = false, unique = true, updatable = false)
	private UUID publicId;

	/** Stored lowercase and trimmed. */
	@Column(nullable = false, unique = true, length = 255)
	private String email;

	/** BCrypt hash; never exposed or logged. */
	@Column(name = "password_hash", nullable = false, length = 255)
	private String passwordHash;

	@Column(name = "first_name", nullable = false, length = 100)
	private String firstName;

	@Column(name = "last_name", nullable = false, length = 100)
	private String lastName;

	@Column(name = "is_active", nullable = false)
	private boolean active;

	/** Blocked independently from {@code active}; either one removes access immediately. */
	@Column(name = "is_blocked", nullable = false)
	private boolean blocked;

	@Column(name = "last_login_at")
	private Instant lastLoginAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected PlatformUser() {
	}

	/** Creates a new active user; {@code email} must already be normalized and {@code passwordHash} hashed. */
	public static PlatformUser create(String email, String passwordHash, String firstName, String lastName) {
		PlatformUser user = new PlatformUser();
		user.publicId = UUID.randomUUID();
		user.email = email;
		user.passwordHash = passwordHash;
		user.firstName = firstName;
		user.lastName = lastName;
		user.active = true;
		user.createdAt = Instant.now();
		user.updatedAt = user.createdAt;
		return user;
	}

	/** Partial update: only non-null arguments are applied. */
	public void update(String newFirstName, String newLastName) {
		if (newFirstName != null) {
			this.firstName = newFirstName;
		}
		if (newLastName != null) {
			this.lastName = newLastName;
		}
		touch();
	}

	public void changePasswordHash(String newPasswordHash) {
		this.passwordHash = newPasswordHash;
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

	public boolean isActive() {
		return active;
	}

	public boolean isBlocked() {
		return blocked;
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

	/** Never includes the password hash. */
	@Override
	public String toString() {
		return "PlatformUser[publicId=" + publicId + ", active=" + active + ", blocked=" + blocked + "]";
	}
}
