package com.kodicia.billing.crypto;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * The per-row rules of the re-encryption, free of any database, transaction or scheduling concern:
 * <ol>
 * <li>decrypt the stored value (an unknown key id is {@code UNKNOWN_KEY}, anything else that cannot be read is
 * {@code CORRUPT}: the row is left untouched and counted);</li>
 * <li>encrypt it under the ACTIVE key (v2);</li>
 * <li><b>verify before write</b>: decrypt the new value and compare it with the plaintext in memory, and check that it really
 * names the active key; a mismatch is {@code CORRUPT} and nothing is written;</li>
 * <li>replace the stored value only if the row is still exactly what was read ({@link EncryptedColumn#replaceIfUnchanged}): a
 * concurrent change by a normal request wins and the row is reported as a conflict.</li>
 * </ol>
 * A dry run performs the first three steps and counts the row as "would be processed", writing nothing.
 *
 * <p>Plaintext lives only in local variables of one iteration; nothing here logs, stores or returns plaintext, ciphertext or
 * key material, and the result carries counts only.
 */
public final class ReencryptionBatchProcessor {

	private final CredentialsCipher cipher;

	public ReencryptionBatchProcessor(CredentialsCipher cipher) {
		this.cipher = cipher;
	}

	public Result process(EncryptedColumn column, List<EncryptedRow> rows, boolean dryRun) {
		long processed = 0;
		long unknownKey = 0;
		long corrupt = 0;
		long conflicts = 0;
		for (EncryptedRow row : rows) {
			String plaintext;
			try {
				plaintext = cipher.decrypt(row.ciphertext());
			}
			catch (UnknownKeyIdException e) {
				unknownKey++;
				continue;
			}
			catch (RuntimeException e) {
				corrupt++;
				continue;
			}
			String reencrypted;
			try {
				reencrypted = cipher.encrypt(plaintext);
				if (!cipher.isUnderActiveKey(reencrypted) || !sameText(plaintext, cipher.decrypt(reencrypted))) {
					corrupt++;
					continue;
				}
			}
			catch (RuntimeException e) {
				corrupt++;
				continue;
			}
			if (dryRun) {
				processed++;
			}
			else if (column.replaceIfUnchanged(row, reencrypted)) {
				processed++;
			}
			else {
				conflicts++;
			}
		}
		return new Result(processed, unknownKey, corrupt, conflicts);
	}

	private static boolean sameText(String a, String b) {
		return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
	}

	/** Counts only. {@code conflicts} are rows a normal request changed between the read and the write. */
	public record Result(long processed, long unknownKey, long corrupt, long conflicts) {
	}
}
