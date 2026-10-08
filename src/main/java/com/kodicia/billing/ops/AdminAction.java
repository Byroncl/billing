package com.kodicia.billing.ops;

/**
 * What a staff member did through the admin ops API: the closed list of audited actions. {@code WEBHOOK_REDELIVER} is
 * reserved for the redelivery of a webhook (T38b); the audit table already accepts it.
 */
public enum AdminAction {
	OUTBOX_RETRY, OUTBOX_CANCEL, WEBHOOK_REDELIVER
}
