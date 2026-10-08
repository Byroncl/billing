package com.kodicia.billing.ops;

/**
 * The fixed result of an audited action. {@link #OK} means the effect happened in the same transaction; every other value
 * is a refusal (the effect did NOT happen) and names the reason. The redelivery codes are reserved for T38b.
 */
public enum AuditResult {
	OK,
	/** The job is not in a state this action accepts (for example DONE, PROCESSING or already canceled). */
	STATE_NOT_ALLOWED,
	/** The job's transaction is already final, so a retry could never be useful. */
	TRANSACTION_FINAL,
	/** Redelivery only: the transaction has no final status yet. */
	TRANSACTION_NOT_FINAL,
	/** Redelivery only: the webhook job is still PENDING or PROCESSING. */
	JOB_IN_FLIGHT,
	/** Redelivery only: the limit of redeliveries per transaction and day is used up. */
	RATE_LIMITED
}
