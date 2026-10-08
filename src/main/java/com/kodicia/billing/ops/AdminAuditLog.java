package com.kodicia.billing.ops;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * One row of the append-only staff audit trail. Inserted once, in the same transaction as the effect it describes, and
 * never changed or removed: the entity is {@link Immutable} (Hibernate never writes an UPDATE for it), has no setters, and its
 * repository offers no update or delete. No free text, no payload, no address: only who, what, on which object, and the
 * fixed result.
 */
@Entity
@Immutable
@Table(name = "admin_audit_log")
public class AdminAuditLog {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "platform_user_id", nullable = false, updatable = false)
	private Long platformUserId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false, length = 30)
	private AdminAction action;

	@Enumerated(EnumType.STRING)
	@Column(name = "target_type", nullable = false, updatable = false, length = 30)
	private AuditTargetType targetType;

	@Column(name = "target_public_id", nullable = false, updatable = false)
	private UUID targetPublicId;

	/** The second object of the action (the role of an assignment); null for every action that has only one. */
	@Column(name = "related_public_id", updatable = false)
	private UUID relatedPublicId;

	@Enumerated(EnumType.STRING)
	@Column(name = "result_code", nullable = false, updatable = false, length = 30)
	private AuditResult result;

	@Column(name = "occurred_at", nullable = false, updatable = false)
	private Instant occurredAt;

	protected AdminAuditLog() {
	}

	public static AdminAuditLog create(Long platformUserId, AdminAction action, AuditTargetType targetType,
			UUID targetPublicId, AuditResult result, Instant occurredAt) {
		return create(platformUserId, action, targetType, targetPublicId, null, result, occurredAt);
	}

	/** An entry that names a second object ({@code relatedPublicId}, for example the role of an assignment). */
	public static AdminAuditLog create(Long platformUserId, AdminAction action, AuditTargetType targetType,
			UUID targetPublicId, UUID relatedPublicId, AuditResult result, Instant occurredAt) {
		AdminAuditLog entry = new AdminAuditLog();
		entry.platformUserId = platformUserId;
		entry.action = action;
		entry.targetType = targetType;
		entry.targetPublicId = targetPublicId;
		entry.relatedPublicId = relatedPublicId;
		entry.result = result;
		entry.occurredAt = occurredAt;
		return entry;
	}

	public Long getId() {
		return id;
	}

	public Long getPlatformUserId() {
		return platformUserId;
	}

	public AdminAction getAction() {
		return action;
	}

	public AuditTargetType getTargetType() {
		return targetType;
	}

	public UUID getTargetPublicId() {
		return targetPublicId;
	}

	public UUID getRelatedPublicId() {
		return relatedPublicId;
	}

	public AuditResult getResult() {
		return result;
	}

	public Instant getOccurredAt() {
		return occurredAt;
	}
}
