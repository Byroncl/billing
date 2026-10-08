package com.kodicia.billing.crypto;

/** What one executed batch of a run leaves to do. */
public enum StepOutcome {

	/** A batch (or a pass boundary) was processed and more work remains: run the job again soon. */
	MORE,

	/** The run is over (completed, canceled, failed) or does not exist: nothing left to do. */
	FINISHED,

	/** Another instance is executing a batch of this run right now: nothing was done, try again shortly. */
	BUSY
}
