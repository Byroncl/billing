package com.kodicia.billing.transactions.adapter;

/** Outcome of a charge; {@code gatewayReference} is the gateway's own id (nullable, max 100 chars kept). */
public record ChargeResult(Outcome outcome, String gatewayReference) {

	public enum Outcome {
		APPROVED, DECLINED, FAILED
	}

	public static ChargeResult approved(String gatewayReference) {
		return new ChargeResult(Outcome.APPROVED, gatewayReference);
	}

	public static ChargeResult declined(String gatewayReference) {
		return new ChargeResult(Outcome.DECLINED, gatewayReference);
	}

	public static ChargeResult failed(String gatewayReference) {
		return new ChargeResult(Outcome.FAILED, gatewayReference);
	}
}
