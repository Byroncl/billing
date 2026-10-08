package com.kodicia.billing.transactions.domain;

/** Unknown refund, or one that belongs to another tenant (HTTP 404). */
public class RefundNotFoundException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public RefundNotFoundException() {
		super("Refund not found", null, false, false);
	}
}
