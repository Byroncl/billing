package com.kodicia.billing.outbox;

/**
 * What a handler decided about a job: finished ({@link Kind#DONE}), deliberately not processed
 * ({@link Kind#SKIPPED}) or to be retried later ({@link Kind#RETRY}). The retry reason is stored in the job's
 * {@code last_error}: it must never contain credentials, tokens or other secrets.
 */
public record JobOutcome(Kind kind, String reason) {

	public enum Kind {
		DONE, SKIPPED, RETRY
	}

	public static JobOutcome done() {
		return new JobOutcome(Kind.DONE, null);
	}

	public static JobOutcome skipped() {
		return new JobOutcome(Kind.SKIPPED, null);
	}

	public static JobOutcome retry(String reason) {
		return new JobOutcome(Kind.RETRY, reason);
	}
}
