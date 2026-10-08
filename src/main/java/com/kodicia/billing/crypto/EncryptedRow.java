package com.kodicia.billing.crypto;

/**
 * One row of an encrypted column as read for re-encryption: its id, its optimistic version (null for tables without
 * one) and its stored ciphertext. {@code toString} never prints the ciphertext.
 */
public record EncryptedRow(long id, Long version, String ciphertext) {

	@Override
	public String toString() {
		return "EncryptedRow[id=" + id + ", version=" + version + "]";
	}
}
