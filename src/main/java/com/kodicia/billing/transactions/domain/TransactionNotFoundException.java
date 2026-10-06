package com.kodicia.billing.transactions.domain;

/** Unknown transaction, or one that belongs to another tenant (HTTP 404). */
public class TransactionNotFoundException extends RuntimeException {

	public TransactionNotFoundException() {
		super("Transaction not found");
	}
}
