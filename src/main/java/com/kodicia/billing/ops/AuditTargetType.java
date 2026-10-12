package com.kodicia.billing.ops;

/**
 * The kind of object an audited action was aimed at (the audit row stores its public id). Like {@link AdminAction} this enum
 * is the single list of accepted values since V30. {@code ROLE}, {@code PLATFORM_USER} and {@code TENANT_USER} belong to the
 * role and assignment APIs (T40b2); {@code REFUND} is the refund whose webhook was redelivered.
 */
public enum AuditTargetType {
	OUTBOX_JOB, TRANSACTION, ROLE, PLATFORM_USER, TENANT_USER, REFUND
}
