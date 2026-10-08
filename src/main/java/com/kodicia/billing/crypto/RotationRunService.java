package com.kodicia.billing.crypto;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.shared.InvalidQueryException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Starts, cancels and fails re-encryption runs: short transactions around the {@code crypto_rotation_runs} table and the outbox.
 *
 * <p><b>At most one active run, race-safe.</b> A new run takes the {@code active_marker} value 1; that column is UNIQUE and is
 * NULL for every finished run (V23), so when two starts race both pass the cheap "is one active?" check but only ONE insert
 * can win the unique constraint: the other fails with an integrity violation, answered as {@link RotationAlreadyRunningException}
 * (409). The run row and its REENCRYPT job are created in the same transaction, so a refused start leaves nothing behind.
 */
@Service
public class RotationRunService {

	public static final int DEFAULT_BATCH_SIZE = 200;
	public static final int MIN_BATCH_SIZE = 1;
	public static final int MAX_BATCH_SIZE = 1000;
	/** A run that is not finished after this long is failed by the outbox deadline (a stuck or abandoned run frees the slot). */
	static final Duration MAX_RUN_DURATION = Duration.ofDays(7);
	/** Stored on the job only: the deadline, not the attempts count, ends a REENCRYPT job. */
	private static final int JOB_MAX_ATTEMPTS = 8;

	private static final Logger log = LoggerFactory.getLogger(RotationRunService.class);

	private final CredentialsCipher cipher;
	private final EncryptedColumns columns;
	private final RotationRunRepository runs;
	private final OutboxService outbox;
	private final TransactionTemplate transaction;
	private final Clock clock;

	public RotationRunService(CredentialsCipher cipher, EncryptedColumns columns, RotationRunRepository runs,
			OutboxService outbox, PlatformTransactionManager transactionManager, Clock clock) {
		this.cipher = cipher;
		this.columns = columns;
		this.runs = runs;
		this.outbox = outbox;
		this.transaction = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	/**
	 * Starts a run that re-encrypts everything not under the active key (or, with {@code dryRun}, only counts and verifies).
	 *
	 * @param batchSize rows per batch, 1 to 1000; null means 200
	 * @throws InvalidQueryException the batch size is out of bounds (400)
	 * @throws RotationAlreadyRunningException a run is already active (409)
	 * @throws NothingToReencryptException every stored secret is already under the active key (422)
	 */
	public RotationRun start(boolean dryRun, Integer batchSize) {
		return transaction.execute(status -> startInTransaction(dryRun, batchSize));
	}

	private RotationRun startInTransaction(boolean dryRun, Integer batchSize) {
		int size = batchSize == null ? DEFAULT_BATCH_SIZE : batchSize;
		if (size < MIN_BATCH_SIZE || size > MAX_BATCH_SIZE) {
			throw new InvalidQueryException("batchSize must be between " + MIN_BATCH_SIZE + " and " + MAX_BATCH_SIZE + ".");
		}
		if (runs.existsByActiveMarkerIsNotNull()) {
			throw new RotationAlreadyRunningException();
		}
		String active = cipher.activeKeyId();
		List<String> ids = cipher.keyIds();
		boolean pending = columns.all().stream().anyMatch(column -> column.countByKeyId(ids).entrySet().stream()
				.anyMatch(entry -> !entry.getKey().equals(active) && entry.getValue() > 0));
		if (!pending) {
			throw new NothingToReencryptException();
		}
		Instant now = clock.instant();
		RotationRun run = RotationRun.start(dryRun, active, size, columns.all().stream().map(EncryptedColumn::name).toList(),
				now);
		try {
			run = runs.saveAndFlush(run);
		}
		catch (DataIntegrityViolationException e) {
			// Lost the race on the unique active marker: another start won.
			throw new RotationAlreadyRunningException();
		}
		outbox.enqueue(ReencryptJobHandler.TYPE, run.getId(), null, JOB_MAX_ATTEMPTS, Duration.ZERO,
				now.plus(MAX_RUN_DURATION));
		log.info("Re-encryption run {} started (dryRun={}, batchSize={}, active key {})", run.getPublicId(), dryRun, size, active);
		return run;
	}

	/**
	 * Asks the active run to stop after its current batch. Idempotent while the run is still active.
	 *
	 * @throws NoActiveRotationException no run is active (409)
	 */
	public RotationRun cancel() {
		return transaction.execute(status -> cancelInTransaction());
	}

	private RotationRun cancelInTransaction() {
		RotationRun run = runs.lockActive().orElseThrow(NoActiveRotationException::new);
		if (!run.isCancelRequested()) {
			run.requestCancel();
			run = runs.saveAndFlush(run);
			log.info("Re-encryption run {} cancel requested", run.getPublicId());
		}
		return run;
	}

	/** The most recent run, whatever its state. */
	public Optional<RotationRun> lastRun() {
		return runs.findFirstByOrderByIdDesc();
	}

	/** Ends the run as FAILED with a fixed code (a run that is already over is left alone). */
	public void failRun(long runId, String code) {
		transaction.executeWithoutResult(status -> failInTransaction(runId, code));
	}

	private void failInTransaction(long runId, String code) {
		runs.lockById(runId).filter(run -> run.getStatus() == RotationStatus.RUNNING).ifPresent(run -> {
			run.fail(clock.instant(), code);
			runs.saveAndFlush(run);
			log.warn("Re-encryption run {} failed: {}", run.getPublicId(), code);
		});
	}
}
