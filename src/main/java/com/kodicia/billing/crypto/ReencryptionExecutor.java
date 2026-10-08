package com.kodicia.billing.crypto;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes ONE step of a run per call, in ONE short database transaction: the unit the outbox job repeats.
 *
 * <p><b>A step is exactly one of:</b> noticing that the run was canceled (CANCELED), that the active key changed (FAILED), that
 * every column is done (COMPLETED), the end of a pass over a column (next pass, or the column is DONE), or ONE batch of at most
 * {@code batchSize} rows of the current column. Columns are processed one at a time in registry order.
 *
 * <p><b>Exclusive per run, never a wait.</b> The step first takes the run row with {@code FOR UPDATE SKIP LOCKED}: when another
 * instance is inside a batch of the same run the row is skipped and the step answers {@link StepOutcome#BUSY} at once (the job
 * defers and tries again), so two instances never process the same run concurrently, and an instance never waits on a lock.
 * Stored progress and the re-encrypted rows commit TOGETHER: after a crash (the transaction never commits) both are exactly as
 * before the step, so a resumed run continues from the stored last id and a row is never counted twice. The rows are also claimed
 * with {@code FOR UPDATE SKIP LOCKED} (and rewritten by a compare-and-set), which protects them against normal requests.
 *
 * <p><b>Passes.</b> Pass 1 walks the column forward by id from 0 (the resume cursor is the last id looked at). Rows that a normal
 * request changed or locked meanwhile (CONFLICT) are skipped; when the pass ends with conflicts, up to {@value #MAX_PASSES}
 * passes in total rescan the column from 0 (rows already under the active key no longer match, so only the leftovers are
 * seen), after which the conflicts that remain stay REPORTED. Permanent failures (UNKNOWN_KEY, CORRUPT) are counted in pass 1
 * only and left untouched; they reappear in later passes but are not counted again, so no row can cause an endless re-scan: every
 * batch moves the cursor forward and there are at most {@value #MAX_PASSES} passes.
 *
 * <p>Never logs or stores plaintext, ciphertext or key material; the log lines carry public ids and counts.
 */
@Component
public class ReencryptionExecutor {

	/** Pass 1 plus at most two follow-up passes for rows a normal request changed meanwhile. */
	static final int MAX_PASSES = 3;

	private static final Logger log = LoggerFactory.getLogger(ReencryptionExecutor.class);
	private static final String LOCK_RUN = "select id from crypto_rotation_runs where id = ? for update skip locked";

	private final CredentialsCipher cipher;
	private final EncryptedColumns columns;
	private final RotationRunRepository runs;
	private final TransactionTemplate transaction;
	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final ReencryptionBatchProcessor processor;

	public ReencryptionExecutor(CredentialsCipher cipher, EncryptedColumns columns, RotationRunRepository runs,
			PlatformTransactionManager transactionManager, JdbcTemplate jdbc, Clock clock) {
		this.cipher = cipher;
		this.columns = columns;
		this.runs = runs;
		this.transaction = new TransactionTemplate(transactionManager);
		this.jdbc = jdbc;
		this.clock = clock;
		this.processor = new ReencryptionBatchProcessor(cipher);
	}

	/** Runs one step of the run with the internal id {@code runId}. */
	public StepOutcome step(long runId) {
		return transaction.execute(status -> stepInTransaction(runId));
	}

	private StepOutcome stepInTransaction(long runId) {
		if (jdbc.queryForList(LOCK_RUN, Long.class, runId).isEmpty()) {
			Integer exists = jdbc.queryForObject("select count(*) from crypto_rotation_runs where id = ?", Integer.class, runId);
			return exists != null && exists > 0 ? StepOutcome.BUSY : StepOutcome.FINISHED;
		}
		RotationRun run = runs.findById(runId).orElse(null);
		if (run == null || run.getStatus() != RotationStatus.RUNNING) {
			return StepOutcome.FINISHED;
		}
		Instant now = clock.instant();
		if (!cipher.activeKeyId().equals(run.getActiveKeyId())) {
			// The configuration changed under a running run: its target key is no longer the active one.
			run.fail(now, RotationRun.ERROR_ACTIVE_KEY_CHANGED);
			runs.saveAndFlush(run);
			log.warn("Re-encryption run {} failed: the active key changed", run.getPublicId());
			return StepOutcome.FINISHED;
		}
		if (run.isCancelRequested()) {
			run.cancel(now);
			runs.saveAndFlush(run);
			log.info("Re-encryption run {} canceled", run.getPublicId());
			return StepOutcome.FINISHED;
		}
		RotationProgress progress = run.getProgress();
		EncryptedColumn current = null;
		for (EncryptedColumn column : columns.all()) {
			if (progress.column(column.name()).state() != ColumnState.DONE && current == null) {
				current = column;
			}
		}
		if (current == null) {
			run.complete(now);
			run.setProgress(progress);
			runs.saveAndFlush(run);
			log.info("Re-encryption run {} completed{}", run.getPublicId(), run.isDryRun() ? " (dry run)" : "");
			return StepOutcome.FINISHED;
		}
		batch(run, current, progress.column(current.name()));
		run.setProgress(progress);
		runs.saveAndFlush(run);
		return StepOutcome.MORE;
	}

	/** One batch (or one pass boundary) of {@code column}. Mutates {@code cp}; the caller stores the document. */
	private void batch(RotationRun run, EncryptedColumn column, RotationProgress.ColumnProgress cp) {
		String active = run.getActiveKeyId();
		boolean dry = run.isDryRun();
		List<EncryptedRow> readable = column.nextBatch(active, cp.lastId, run.getBatchSize());
		List<EncryptedRow> claimed = dry ? readable : column.nextBatchClaimed(active, cp.lastId, run.getBatchSize());
		if (readable.isEmpty() && claimed.isEmpty()) {
			endOfPass(cp, dry);
			return;
		}
		// Rows another transaction (a normal request) holds are skipped by the claim: they are conflicts of this pass.
		Set<Long> claimedIds = new HashSet<>();
		claimed.forEach(r -> claimedIds.add(r.id()));
		long locked = readable.stream().filter(r -> !claimedIds.contains(r.id())).count();
		ReencryptionBatchProcessor.Result result = processor.process(column, claimed, dry);
		long last = cp.lastId;
		for (EncryptedRow row : readable) {
			last = Math.max(last, row.id());
		}
		for (EncryptedRow row : claimed) {
			last = Math.max(last, row.id());
		}
		cp.state = ColumnState.RUNNING;
		cp.lastId = last;
		cp.processed += result.processed();
		cp.conflict += result.conflicts() + locked;
		if (cp.pass == 1) {
			// Permanent failures are counted once, in the forward pass: later passes see the same rows again.
			cp.unknownKey += result.unknownKey();
			cp.corrupt += result.corrupt();
		}
	}

	private static void endOfPass(RotationProgress.ColumnProgress cp, boolean dry) {
		if (dry || cp.conflict == 0 || cp.pass >= MAX_PASSES) {
			cp.state = ColumnState.DONE;
		}
		else {
			cp.pass++;
			cp.lastId = 0;
			cp.conflict = 0;
			cp.state = ColumnState.RUNNING;
		}
	}
}
