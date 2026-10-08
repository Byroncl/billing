package com.kodicia.billing.crypto;

/** Lifecycle of one re-encryption run. RUNNING is the only active state; the other three are final. */
public enum RotationStatus {
	RUNNING, COMPLETED, CANCELED, FAILED
}
