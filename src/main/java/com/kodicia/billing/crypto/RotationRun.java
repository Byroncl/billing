package com.kodicia.billing.crypto;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One re-encryption run (table {@code crypto_rotation_runs}). Counts and states only, never key material or ciphertext. At most
 * one run is active (RUNNING) at a time: the {@code active_marker} column holds 1 while RUNNING and NULL afterwards and carries
 * a UNIQUE constraint, so two concurrent starts cannot both insert (see V23).
 */
@Entity
@Table(name = "crypto_rotation_runs")
public class RotationRun {

	/** Fixed codes stored in the progress document when a run FAILS. */
	public static final String ERROR_STEP_FAILED = "STEP_FAILED";
	public static final String ERROR_DEADLINE = "DEADLINE";
	public static final String ERROR_ACTIVE_KEY_CHANGED = "ACTIVE_KEY_CHANGED";

	static final short ACTIVE = 1;

	/** Internal surrogate key. Never exposed in the API (the public id is). */
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "public_id", nullable = false, updatable = false)
	private UUID publicId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private RotationStatus status;

	@Column(name = "dry_run", nullable = false, updatable = false)
	private boolean dryRun;

	@Column(name = "active_key_id", nullable = false, updatable = false, length = 8)
	private String activeKeyId;

	@Column(name = "batch_size", nullable = false, updatable = false)
	private int batchSize;

	@Column(name = "cancel_requested", nullable = false)
	private boolean cancelRequested;

	/** 1 while RUNNING, NULL afterwards (UNIQUE: at most one active run). */
	@Column(name = "active_marker")
	private Short activeMarker;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "progress")
	private Map<String, Object> progress;

	@Column(name = "started_at", nullable = false, updatable = false)
	private Instant startedAt;

	@Column(name = "finished_at")
	private Instant finishedAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected RotationRun() {
	}

	/** A new RUNNING run with every named column PENDING. */
	public static RotationRun start(boolean dryRun, String activeKeyId, int batchSize, Collection<String> columnNames,
			Instant now) {
		RotationRun run = new RotationRun();
		run.publicId = UUID.randomUUID();
		run.status = RotationStatus.RUNNING;
		run.dryRun = dryRun;
		run.activeKeyId = activeKeyId;
		run.batchSize = batchSize;
		run.activeMarker = ACTIVE;
		run.startedAt = now;
		run.progress = RotationProgress.initial(columnNames).toMap();
		return run;
	}

	/** Asks the job to stop at the next batch boundary. */
	public void requestCancel() {
		this.cancelRequested = true;
	}

	public void complete(Instant now) {
		finish(RotationStatus.COMPLETED, now);
	}

	public void cancel(Instant now) {
		finish(RotationStatus.CANCELED, now);
	}

	/** Ends the run as FAILED with a fixed {@code code} (never a message: it may come from a lower layer). */
	public void fail(Instant now, String code) {
		RotationProgress document = getProgress();
		document.setError(code);
		this.progress = document.toMap();
		finish(RotationStatus.FAILED, now);
	}

	private void finish(RotationStatus terminal, Instant now) {
		this.status = terminal;
		this.finishedAt = now;
		this.activeMarker = null;
	}

	/** A copy of the progress document: change it and store it back with {@link #setProgress}. */
	public RotationProgress getProgress() {
		return RotationProgress.fromMap(progress);
	}

	public void setProgress(RotationProgress document) {
		this.progress = document.toMap();
	}

	public Long getId() {
		return id;
	}

	public UUID getPublicId() {
		return publicId;
	}

	public RotationStatus getStatus() {
		return status;
	}

	public boolean isDryRun() {
		return dryRun;
	}

	public String getActiveKeyId() {
		return activeKeyId;
	}

	public int getBatchSize() {
		return batchSize;
	}

	public boolean isCancelRequested() {
		return cancelRequested;
	}

	/** True while the run holds the single active slot. */
	public boolean isActive() {
		return activeMarker != null;
	}

	public Instant getStartedAt() {
		return startedAt;
	}

	public Instant getFinishedAt() {
		return finishedAt;
	}

	public Long getVersion() {
		return version;
	}

	@Override
	public String toString() {
		return "RotationRun[publicId=" + publicId + ", status=" + status + ", dryRun=" + dryRun + "]";
	}
}
