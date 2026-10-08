package com.kodicia.billing.transactions.domain;

/**
 * A refund request the current state of the payment or the gateway does not allow (HTTP 409). The detail is ONE fixed sentence
 * per {@link Refusal}: it names neither the provider nor internal ids and never carries request data.
 */
public class RefundRefusedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** Why the request was refused. */
	public enum Refusal {
		TRANSACTION_NOT_APPROVED("Only an approved transaction can be refunded."),
		CAPABILITY_UNAVAILABLE("The gateway does not support refunds for this tenant."),
		PARTIAL_NOT_SUPPORTED("The gateway only refunds the whole transaction amount."),
		WINDOW_CLOSED("The gateway's refund window for this transaction has closed."),
		AMOUNT_EXCEEDS_REFUNDABLE("The amount exceeds what can still be refunded for this transaction.");

		private final String message;

		Refusal(String message) {
			this.message = message;
		}

		public String message() {
			return message;
		}
	}

	private final Refusal refusal;

	public RefundRefusedException(Refusal refusal) {
		super(refusal.message(), null, false, false);
		this.refusal = refusal;
	}

	public Refusal refusal() {
		return refusal;
	}
}
