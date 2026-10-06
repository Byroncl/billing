package com.kodicia.billing.apikeys.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "api_keys")
public class ApiKey {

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

	@Column(nullable = false, length = 100)
	private String name;

	/** Non-secret leading characters of the key, used to identify it. */
	@Column(name = "key_prefix", nullable = false, updatable = false, length = 12)
	private String keyPrefix;

	/** SHA-256 hex of the secret; never exposed or logged. */
	@Column(name = "key_hash", nullable = false, unique = true, updatable = false, length = 64)
	private String keyHash;

	@Column(name = "is_active", nullable = false)
	private boolean active;

	@Column(name = "expires_at")
	private Instant expiresAt;

	@Column(name = "last_used_at")
	private Instant lastUsedAt;

	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "api_key_scopes", joinColumns = @JoinColumn(name = "api_key_id"))
	@Enumerated(EnumType.STRING)
	@Column(name = "scope", nullable = false, length = 50)
	private Set<ApiKeyScope> scopes = new HashSet<>();

	/** Normalized CIDR entries (see {@link AllowedIps}); empty means no IP restriction. */
	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "api_key_allowed_ips", joinColumns = @JoinColumn(name = "api_key_id"))
	@Column(name = "cidr", nullable = false, length = 50)
	private Set<String> allowedIps = new HashSet<>();

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected ApiKey() {
	}

	/** Creates a new active key; {@code keyHash} must already be hashed. */
	public static ApiKey create(Long tenantId, String name, Set<ApiKeyScope> scopes, Instant expiresAt,
			String keyPrefix, String keyHash) {
		return create(tenantId, name, scopes, expiresAt, keyPrefix, keyHash, Set.of());
	}

	/** As above, with an already normalized IP allowlist (see {@link AllowedIps#normalize}). */
	public static ApiKey create(Long tenantId, String name, Set<ApiKeyScope> scopes, Instant expiresAt,
			String keyPrefix, String keyHash, Set<String> allowedIps) {
		ApiKey key = new ApiKey();
		key.allowedIps = new HashSet<>(allowedIps);
		key.publicId = UUID.randomUUID();
		key.tenantId = tenantId;
		key.name = name;
		key.scopes = new HashSet<>(scopes);
		key.expiresAt = expiresAt;
		key.keyPrefix = keyPrefix;
		key.keyHash = keyHash;
		key.active = true;
		key.createdAt = Instant.now();
		key.updatedAt = key.createdAt;
		return key;
	}

	/** Partial update: only non-null arguments are applied (scopes are replaced as a whole). */
	public void update(String newName, Set<ApiKeyScope> newScopes, Instant newExpiresAt) {
		update(newName, newScopes, newExpiresAt, null);
	}

	/**
	 * As above; {@code newAllowedIps} (already normalized) replaces the list when non-null, and an empty set removes
	 * the restriction.
	 */
	public void update(String newName, Set<ApiKeyScope> newScopes, Instant newExpiresAt, Set<String> newAllowedIps) {
		if (newAllowedIps != null) {
			this.allowedIps.clear();
			this.allowedIps.addAll(newAllowedIps);
		}
		if (newName != null) {
			this.name = newName;
		}
		if (newScopes != null) {
			this.scopes.clear();
			this.scopes.addAll(newScopes);
		}
		if (newExpiresAt != null) {
			this.expiresAt = newExpiresAt;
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

	public Long getTenantId() {
		return tenantId;
	}

	public String getName() {
		return name;
	}

	public String getKeyPrefix() {
		return keyPrefix;
	}

	public String getKeyHash() {
		return keyHash;
	}

	public boolean isActive() {
		return active;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public Instant getLastUsedAt() {
		return lastUsedAt;
	}

	public Set<ApiKeyScope> getScopes() {
		return scopes.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(EnumSet.copyOf(scopes));
	}

	/** Sorted, unmodifiable view of the normalized allowlist. */
	public Set<String> getAllowedIps() {
		return Collections.unmodifiableSet(new TreeSet<>(allowedIps));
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

	/** Never includes the hash. */
	@Override
	public String toString() {
		return "ApiKey[publicId=" + publicId + ", name=" + name + ", keyPrefix=" + keyPrefix + "]";
	}
}
