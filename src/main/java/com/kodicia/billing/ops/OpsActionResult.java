package com.kodicia.billing.ops;

/**
 * What an audited staff action did. The audit row is already written in the same transaction either way; the caller turns a
 * refusal into the 409 AFTER the transaction committed (so the refusal row stays).
 */
public record OpsActionResult(AuditResult result) {

	public boolean ok() {
		return result == AuditResult.OK;
	}
}
