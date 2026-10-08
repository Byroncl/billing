package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The per-row rules of the re-encryption (decrypt, encrypt under the active key, VERIFY, compare-and-set), on an in-memory
 * column: no database, no Spring. The same rules run against real tables in the job tests.
 */
class ReencryptionBatchProcessorTest {

	static final String KEY0 = LegacyCiphertexts.TEST_KEY;
	static final String KEY1 = Base64.getEncoder()
			.encodeToString("processor-key-k1-0123456789abcde".getBytes(StandardCharsets.UTF_8));

	final CredentialsCipher oldCipher = new CredentialsCipher(KEY0);
	final CredentialsCipher newCipher = new CredentialsCipher(KEY0, "k1:" + KEY1, "k1");
	final MemoryColumn column = new MemoryColumn();
	final ReencryptionBatchProcessor processor = new ReencryptionBatchProcessor(newCipher);

	/** An in-memory column that records every write and can simulate a concurrent change winning. */
	static final class MemoryColumn implements EncryptedColumn {

		final Map<Long, String> values = new LinkedHashMap<>();
		final List<Long> writes = new ArrayList<>();
		final Set<Long> conflicting = new java.util.HashSet<>();

		@Override
		public String table() {
			return "memory";
		}

		@Override
		public String idColumn() {
			return "id";
		}

		@Override
		public String column() {
			return "secret_encrypted";
		}

		@Override
		public boolean versioned() {
			return false;
		}

		@Override
		public Set<Class<?>> writers() {
			return Set.of();
		}

		@Override
		public Map<String, Long> countByKeyId(Collection<String> knownKeyIds) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<EncryptedRow> nextBatch(String activeKeyId, long afterId, int limit) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<EncryptedRow> nextBatchClaimed(String activeKeyId, long afterId, int limit) {
			throw new UnsupportedOperationException();
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			if (conflicting.contains(expected.id()) || !values.get(expected.id()).equals(expected.ciphertext())) {
				return false;
			}
			values.put(expected.id(), newCiphertext);
			writes.add(expected.id());
			return true;
		}

		List<EncryptedRow> rows() {
			List<EncryptedRow> rows = new ArrayList<>();
			values.forEach((id, value) -> rows.add(new EncryptedRow(id, null, value)));
			return rows;
		}
	}

	@Test
	void legacyAndOldKeyRowsMoveToTheActiveKeyAndRoundTrip() {
		column.values.put(1L, LegacyCiphertexts.encrypt(KEY0, "legacy-plain"));
		column.values.put(2L, oldCipher.encrypt("k0-plain"));

		ReencryptionBatchProcessor.Result result = processor.process(column, column.rows(), false);

		assertThat(result.processed()).isEqualTo(2);
		assertThat(result.unknownKey()).isZero();
		assertThat(result.corrupt()).isZero();
		assertThat(result.conflicts()).isZero();
		assertThat(newCipher.keyIdOf(column.values.get(1L))).contains("k1");
		assertThat(newCipher.keyIdOf(column.values.get(2L))).contains("k1");
		assertThat(newCipher.decrypt(column.values.get(1L))).isEqualTo("legacy-plain");
		assertThat(newCipher.decrypt(column.values.get(2L))).isEqualTo("k0-plain");
	}

	@Test
	void aCorruptedCiphertextIsCountedAndTheRowIsLeftUntouched() {
		String good = oldCipher.encrypt("good");
		String stored = oldCipher.encrypt("bad");
		// Flip one character in the middle of the payload: the GCM tag no longer matches.
		int at = stored.length() / 2;
		String corrupted = stored.substring(0, at) + (stored.charAt(at) == 'A' ? 'B' : 'A') + stored.substring(at + 1);
		column.values.put(1L, corrupted);
		column.values.put(2L, good);

		ReencryptionBatchProcessor.Result result = processor.process(column, column.rows(), false);

		assertThat(result.corrupt()).isEqualTo(1);
		assertThat(result.processed()).isEqualTo(1);
		assertThat(column.values.get(1L)).isEqualTo(corrupted);
		assertThat(column.writes).containsExactly(2L);
	}

	@Test
	void aRowUnderAnUnknownKeyIdIsCountedAndLeftUntouched() {
		String unknown = LegacyCiphertexts.underUnknownKey("secret-of-k7");
		column.values.put(1L, unknown);

		ReencryptionBatchProcessor.Result result = processor.process(column, column.rows(), false);

		assertThat(result.unknownKey()).isEqualTo(1);
		assertThat(result.processed()).isZero();
		assertThat(column.values.get(1L)).isEqualTo(unknown);
		assertThat(column.writes).isEmpty();
	}

	@Test
	void aConcurrentChangeWinsAndIsReportedAsAConflictWithoutOverwriting() {
		column.values.put(1L, oldCipher.encrypt("first"));
		column.values.put(2L, oldCipher.encrypt("second"));
		List<EncryptedRow> read = column.rows();
		// A normal request replaced row 1 after the batch was read.
		column.values.put(1L, oldCipher.encrypt("newer-value"));

		ReencryptionBatchProcessor.Result result = processor.process(column, read, false);

		assertThat(result.conflicts()).isEqualTo(1);
		assertThat(result.processed()).isEqualTo(1);
		assertThat(oldCipher.decrypt(column.values.get(1L))).isEqualTo("newer-value");
		assertThat(newCipher.keyIdOf(column.values.get(2L))).contains("k1");
	}

	@Test
	void theVerificationStepRefusesToWriteAValueThatDoesNotRoundTrip() {
		column.values.put(1L, oldCipher.encrypt("plain"));
		// An encryptor that produces a valid value for DIFFERENT plaintext: verify-before-write must catch it.
		CredentialsCipher broken = new CredentialsCipher(KEY0, "k1:" + KEY1, "k1") {
			@Override
			public String encrypt(String plaintext) {
				return super.encrypt(plaintext + "-tampered");
			}
		};

		ReencryptionBatchProcessor.Result result = new ReencryptionBatchProcessor(broken).process(column, column.rows(),
				false);

		assertThat(result.corrupt()).isEqualTo(1);
		assertThat(result.processed()).isZero();
		assertThat(column.writes).isEmpty();
	}

	@Test
	void aDryRunCountsWhatWouldHappenAndWritesNothing() {
		column.values.put(1L, oldCipher.encrypt("a"));
		column.values.put(2L, oldCipher.encrypt("b"));
		column.values.put(3L, LegacyCiphertexts.underUnknownKey("c"));
		Map<Long, String> before = new LinkedHashMap<>(column.values);

		ReencryptionBatchProcessor.Result result = processor.process(column, column.rows(), true);

		assertThat(result.processed()).isEqualTo(2);
		assertThat(result.unknownKey()).isEqualTo(1);
		assertThat(column.writes).isEmpty();
		assertThat(column.values).isEqualTo(before);
	}

	@Test
	void aDryRunStillDetectsCorruptRows() {
		column.values.put(1L, "k0.not-valid-base64-!!");

		ReencryptionBatchProcessor.Result result = processor.process(column, column.rows(), true);

		assertThat(result.corrupt()).isEqualTo(1);
		assertThat(result.processed()).isZero();
	}

	@Test
	void theResultNeverPrintsSecrets() {
		column.values.put(1L, oldCipher.encrypt("SENTINEL-PLAINTEXT-777"));

		ReencryptionBatchProcessor.Result result = processor.process(column, column.rows(), false);

		assertThat(result.toString()).doesNotContain("SENTINEL").doesNotContain(column.values.get(1L));
	}
}
