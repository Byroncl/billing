package com.kodicia.billing.transactions.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Record of a processed {@code Idempotency-Key} for one API key (unique per key and string): the canonical request hash, the session it created
 * and the one-time token (AES-GCM encrypted) so the original response can be replayed.
 */
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "tenant_id", nullable = false, updatable = false)
	private Long tenantId;

	@Column(name = "api_key_id", nullable = false, updatable = false)
	private Long apiKeyId;

	@Column(name = "idem_key", nullable = false, updatable = false, length = 128)
	private String idemKey;

	@Column(name = "request_hash", nullable = false, updatable = false, length = 64)
	private String requestHash;

	@Column(name = "checkout_session_id", nullable = false, updatable = false)
	private Long checkoutSessionId;

	@Column(name = "token_encrypted", nullable = false, updatable = false, length = 512)
	private String tokenEncrypted;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "expires_at", nullable = false, updatable = false)
	private Instant expiresAt;

	protected IdempotencyKey() {
	}

	public static IdempotencyKey create(Long tenantId, Long apiKeyId, String idemKey, String requestHash, Long checkoutSessionId,
			String tokenEncrypted, Instant now, Instant expiresAt) {
		IdempotencyKey k = new IdempotencyKey();
		k.tenantId = tenantId;
		k.apiKeyId = apiKeyId;
		k.idemKey = idemKey;
		k.requestHash = requestHash;
		k.checkoutSessionId = checkoutSessionId;
		k.tokenEncrypted = tokenEncrypted;
		k.createdAt = now;
		k.expiresAt = expiresAt;
		return k;
	}

	public Long getId() {
		return id;
	}

	public Long getApiKeyId() {
		return apiKeyId;
	}

	public String getRequestHash() {
		return requestHash;
	}

	public Long getCheckoutSessionId() {
		return checkoutSessionId;
	}

	public String getTokenEncrypted() {
		return tokenEncrypted;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public boolean isExpiredAt(Instant now) {
		return !expiresAt.isAfter(now);
	}

	/** Never print the encrypted token or the key. */
	@Override
	public String toString() {
		return "IdempotencyKey[id=" + id + "]";
	}
}
