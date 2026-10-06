package com.kodicia.billing.outbox;

/**
 * Port implemented by each job type (discovered as a Spring bean). {@link #handle} runs OUTSIDE any database
 * transaction owned by the worker, so it may call external systems; it must be idempotent because a job can run
 * more than once (retries, stale-lock recovery).
 */
public interface OutboxJobHandler {

	/** The job type this handler processes (e.g. {@code CHARGE}). Must be unique among handlers. */
	String type();

	/** Processes the job. Any exception thrown is treated as {@link JobOutcome#retry}. */
	JobOutcome handle(OutboxJob job);

	/**
	 * Called in the same database transaction that marks the job DEAD after its attempts were exhausted, so the
	 * aggregate can be put into a terminal state atomically.
	 */
	default void onExhausted(OutboxJob job) {
	}
}
