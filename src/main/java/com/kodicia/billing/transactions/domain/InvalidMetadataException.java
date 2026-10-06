package com.kodicia.billing.transactions.domain;

/** Metadata is not serializable or exceeds the size limit (HTTP 400). */
public class InvalidMetadataException extends RuntimeException {

	public InvalidMetadataException(String message) {
		super(message);
	}
}
