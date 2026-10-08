package com.kodicia.billing.ops;

/** The kind of object an audited action was aimed at (the audit row stores its public id). */
public enum AuditTargetType {
	OUTBOX_JOB, TRANSACTION
}
