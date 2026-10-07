package com.kodicia.billing.transactions.adapter;

/**
 * Outcome of a charge or status query, provider-neutral. {@code gatewayReference} is the gateway's own id (nullable, max
 * 100 chars kept). {@code providerStatus} is OPTIONAL: the provider's own short status code (for example "3"), kept in the
 * status history; it must be a short fixed code, never provider free text (anything else is dropped before it is stored).
 */
public record ChargeResult(Outcome outcome, String gatewayReference, String providerStatus) {

	/**
	 * What the provider concluded. {@link #CANCELED} is a payment the provider reports as canceled; a provider that cannot
	 * tell a customer cancellation from a bank rejection reports CANCELED, one that can reports DECLINED for the bank.
	 */
	public enum Outcome {
		APPROVED, DECLINED, CANCELED, FAILED
	}

	/** An outcome without a provider status. */
	public ChargeResult(Outcome outcome, String gatewayReference) {
		this(outcome, gatewayReference, null);
	}

	public static ChargeResult approved(String gatewayReference) {
		return new ChargeResult(Outcome.APPROVED, gatewayReference);
	}

	public static ChargeResult approved(String gatewayReference, String providerStatus) {
		return new ChargeResult(Outcome.APPROVED, gatewayReference, providerStatus);
	}

	public static ChargeResult declined(String gatewayReference) {
		return new ChargeResult(Outcome.DECLINED, gatewayReference);
	}

	public static ChargeResult declined(String gatewayReference, String providerStatus) {
		return new ChargeResult(Outcome.DECLINED, gatewayReference, providerStatus);
	}

	public static ChargeResult canceled(String gatewayReference) {
		return new ChargeResult(Outcome.CANCELED, gatewayReference);
	}

	public static ChargeResult canceled(String gatewayReference, String providerStatus) {
		return new ChargeResult(Outcome.CANCELED, gatewayReference, providerStatus);
	}

	public static ChargeResult failed(String gatewayReference) {
		return new ChargeResult(Outcome.FAILED, gatewayReference);
	}

	public static ChargeResult failed(String gatewayReference, String providerStatus) {
		return new ChargeResult(Outcome.FAILED, gatewayReference, providerStatus);
	}
}
