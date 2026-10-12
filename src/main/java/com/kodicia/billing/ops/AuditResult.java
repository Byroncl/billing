package com.kodicia.billing.ops;

import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;

/**
 * The fixed result of an audited action, and (since V33, which dropped the list CHECK of the column) the SINGLE list of the codes
 * the audit table accepts. {@link #OK} means the effect happened in the same transaction; every other value is a refusal (the
 * effect did NOT happen) and names the reason. A code is at most 30 characters (the column length; a test covers it).
 *
 * <p>Codes written before V33 keep their meaning in old rows. {@link #STATE_NOT_ALLOWED}, {@link #TRANSACTION_FINAL},
 * {@link #TRANSACTION_NOT_FINAL}, {@link #JOB_IN_FLIGHT} and {@link #RATE_LIMITED} are still written where no finer code applies;
 * the finer codes below replace {@link #STATE_NOT_ALLOWED} where it used to hide a distinct reason.
 */
public enum AuditResult {
	OK,
	/** Generic: the state does not allow the action and no finer code names why (old rows, and any state not listed below). */
	STATE_NOT_ALLOWED,
	/** The job's transaction is already final, so a retry could never be useful. */
	TRANSACTION_FINAL,
	/** Redelivery of a transaction webhook: the transaction has no final status yet. */
	TRANSACTION_NOT_FINAL,
	/** Redelivery: the webhook job is still PENDING or PROCESSING. */
	JOB_IN_FLIGHT,
	/** Redelivery: the limit of redeliveries per transaction (or refund) and day is used up. */
	RATE_LIMITED,

	/** Outbox retry or cancel: the job is DONE, there is nothing left to do. */
	JOB_DONE,
	/** Outbox retry or cancel: the job is PROCESSING (a worker holds it). Redelivery: the webhook job was SKIPPED or canceled. */
	JOB_PROCESSING,
	/** Outbox retry or cancel, redelivery: the job is SKIPPED (terminal; it never sent anything). */
	JOB_SKIPPED,
	/** Redelivery: there is no webhook job at all (it was never queued, for example a final status that predates webhooks). */
	NO_WEBHOOK_JOB,
	/** Redelivery of a refund webhook: the refund has no final status yet, so it has no webhook to send again. */
	REFUND_NOT_FINAL,

	/** Refund request: only an approved transaction can be refunded. */
	TRANSACTION_NOT_APPROVED,
	/** Refund request: the tenant's gateway does not support refunds. */
	CAPABILITY_UNAVAILABLE,
	/** Refund request: the gateway only refunds the whole amount. */
	PARTIAL_NOT_SUPPORTED,
	/** Refund request: the gateway's refund window has closed. */
	WINDOW_CLOSED,
	/** Refund request: the amount exceeds what is still refundable. */
	AMOUNT_EXCEEDS_REFUNDABLE;

	/** The audit code of a refused refund request: one per {@link Refusal}, with the same name. */
	public static AuditResult forRefundRefusal(Refusal refusal) {
		return valueOf(refusal.name());
	}
}
