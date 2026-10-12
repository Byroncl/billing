package com.kodicia.billing.ops;

/**
 * A staff action the current state does not allow (HTTP 409). The text is ONE fixed sentence per reason: it names no
 * tenant, transaction, error text or internal value.
 */
public class OpsConflictException extends RuntimeException {

	static final String RETRY_STATE = "Only PENDING or DEAD jobs can be retried.";
	static final String CANCEL_STATE = "Only PENDING or DEAD jobs can be canceled.";
	static final String TRANSACTION_FINAL = "The transaction of this job is already final: retrying it could not change anything.";
	static final String REDELIVER_NOT_FINAL = "The transaction has no final status yet, so there is no webhook to deliver again.";
	static final String REDELIVER_IN_FLIGHT = "The webhook is still being delivered. Wait until it succeeds or fails, then ask again.";
	static final String REDELIVER_STATE = "This transaction has no webhook delivery that can be sent again.";
	static final String REDELIVER_LIMIT = "At most " + WebhookRedeliveryService.MAX_PER_WINDOW
			+ " redeliveries per transaction are allowed every 24 hours.";
	static final String REFUND_REDELIVER_STATE = "This refund has no webhook delivery that can be sent again.";
	static final String REFUND_REDELIVER_LIMIT = "At most " + WebhookRedeliveryService.MAX_PER_WINDOW
			+ " redeliveries per refund are allowed every 24 hours.";
	static final String JOB_CHANGED = "The job changed while the request was processed. Reload and try again.";

	public OpsConflictException(String detail) {
		super(detail);
	}

	/** The 409 for a refused action, from the audited reason. */
	public static OpsConflictException refused(AdminAction action, AuditResult reason) {
		return new OpsConflictException(switch (reason) {
			case TRANSACTION_FINAL -> TRANSACTION_FINAL;
			// The finer codes keep the sentence of the generic one they refine: the caller sees the same 409 as before V33.
			case STATE_NOT_ALLOWED, JOB_DONE, JOB_PROCESSING, JOB_SKIPPED, NO_WEBHOOK_JOB -> switch (action) {
				case OUTBOX_CANCEL -> CANCEL_STATE;
				case WEBHOOK_REDELIVER -> REDELIVER_STATE;
				default -> RETRY_STATE;
			};
			case TRANSACTION_NOT_FINAL -> REDELIVER_NOT_FINAL;
			case JOB_IN_FLIGHT -> REDELIVER_IN_FLIGHT;
			case RATE_LIMITED -> REDELIVER_LIMIT;
			default -> throw new IllegalArgumentException("No conflict text for " + reason + " of " + action);
		});
	}

	/** The 409 for a refused redelivery of a refund's webhook, from the audited reason (the wording names the refund). */
	public static OpsConflictException refundRedeliveryRefused(AuditResult reason) {
		return new OpsConflictException(switch (reason) {
			case STATE_NOT_ALLOWED, REFUND_NOT_FINAL, NO_WEBHOOK_JOB, JOB_SKIPPED -> REFUND_REDELIVER_STATE;
			case JOB_IN_FLIGHT -> REDELIVER_IN_FLIGHT;
			case RATE_LIMITED -> REFUND_REDELIVER_LIMIT;
			default -> throw new IllegalArgumentException("No refund redelivery conflict text for " + reason);
		});
	}

	/** The job was changed (for example claimed by a worker) between reading it and writing the change. */
	public static OpsConflictException jobChanged() {
		return new OpsConflictException(JOB_CHANGED);
	}
}
