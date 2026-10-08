package com.kodicia.billing.crypto;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One database column that stores ciphertext produced by the {@code CredentialsCipher}. Every such column MUST be
 * registered as a bean (one implementation per column, normally extending {@link JdbcEncryptedColumn}): the
 * re-encryption job rotates exactly the registered columns, and {@code EncryptedWritersGuardTest} fails if production
 * code encrypts for a column that is not declared here, so a future encrypted column cannot be forgotten.
 *
 * <p>Implementations never read, log or return plaintext; they move ciphertext strings only.
 */
public interface EncryptedColumn {

	String table();

	String idColumn();

	String column();

	/** {@code table.column}: the stable name used by the status output and the run records. */
	default String name() {
		return table() + "." + column();
	}

	/** True when the table has an optimistic {@code version} column (bumped by every replacement). */
	boolean versioned();

	/** The production classes that call {@code encrypt} to write this column; compared by the guard test. */
	Set<Class<?>> writers();

	/**
	 * Exact row counts per key id in one consistent statement: an entry per id of {@code knownKeyIds} (zero when
	 * absent), {@code legacy} (no key prefix), and {@code unknown} (everything else: a key id that is not in the list, or
	 * a malformed value). NULL ciphertexts are not counted. Portable SQL only.
	 */
	Map<String, Long> countByKeyId(Collection<String> knownKeyIds);

	/**
	 * Up to {@code limit} rows with {@code id > afterId} whose ciphertext is NOT under {@code activeKeyId} (legacy, an
	 * old key, an unknown key, or malformed), ordered by id. NULL ciphertexts are skipped. No locks are taken.
	 */
	List<EncryptedRow> nextBatch(String activeKeyId, long afterId, int limit);

	/**
	 * Same rows as {@link #nextBatch} but claimed for processing: {@code FOR UPDATE SKIP LOCKED}, so two concurrent
	 * transactions get disjoint batches. Must run inside a transaction (the locks live until it ends).
	 */
	List<EncryptedRow> nextBatchClaimed(String activeKeyId, long afterId, int limit);

	/**
	 * Atomically replaces the ciphertext only if the row is still what was read: tables with a version column compare
	 * id, version and ciphertext and bump the version; tables without one compare id and the old ciphertext. Returns
	 * false on a conflict (a concurrent change won, or the row is gone), never throws for it.
	 */
	boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext);
}
