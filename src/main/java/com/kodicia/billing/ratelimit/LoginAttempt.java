package com.kodicia.billing.ratelimit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;

/**
 * The login failures of ONE (login kind, account, client address) pair: see {@code V22__login_attempts.sql}. Only
 * hashes are stored. It is always read and changed under a short pessimistic row lock ({@link
 * LoginAttemptRepository#lock}); the policy lives here, with explicit instants, so it is testable without a database.
 */
@Entity
@Table(name = "login_attempts")
public class LoginAttempt {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 16)
	private String kind;

	@Column(name = "subject_hash", nullable = false, length = 64)
	private String subjectHash;

	@Column(name = "ip_hash", nullable = false, length = 64)
	private String ipHash;

	@Column(nullable = false)
	private int failures;

	@Column(name = "first_failure_at")
	private Instant firstFailureAt;

	@Column(name = "last_failure_at", nullable = false)
	private Instant lastFailureAt;

	@Column(name = "locked_until")
	private Instant lockedUntil;

	@Column(nullable = false)
	private int lockouts;

	@Column(name = "last_lockout_at")
	private Instant lastLockoutAt;

	@Version
	@Column(nullable = false)
	private Long version;

	protected LoginAttempt() {
	}

	/** A pair with no failure yet (the lazily created row is inserted by the repository, not through this factory). */
	public static LoginAttempt create(String kind, String subjectHash, String ipHash, Instant now) {
		LoginAttempt a = new LoginAttempt();
		a.kind = kind;
		a.subjectHash = subjectHash;
		a.ipHash = ipHash;
		a.lastFailureAt = now;
		return a;
	}

	/** True while {@code now} is before the end of the lock; at the very end the pair is free again. */
	public boolean isLockedAt(Instant now) {
		return lockedUntil != null && now.isBefore(lockedUntil);
	}

	/**
	 * Records one failed attempt at {@code now} (call it under the row lock). Returns true when THIS failure started a lock.
	 *
	 * <ol>
	 * <li>A failure while the pair is locked is ignored: it neither counts nor extends the lock.</li>
	 * <li>The lockout memory ({@code lockouts}) is forgotten when the last lock is a retention old.</li>
	 * <li>The counter restarts when no failure is open or the window (from the first failure of the window) elapsed.</li>
	 * <li>Reaching {@code maxFailures} locks the pair for {@code min(duration x 2^lockouts, maxDuration)}, counts the
	 * lockout, and restarts the counter, so the failure that locks is itself an ordinary failed attempt.</li>
	 * </ol>
	 */
	public boolean recordFailure(Instant now, LockoutProperties policy) {
		if (isLockedAt(now)) {
			return false;
		}
		if (lockouts > 0 && lastLockoutAt != null && !now.isBefore(lastLockoutAt.plus(policy.retention()))) {
			lockouts = 0;
			lastLockoutAt = null;
		}
		if (failures == 0 || firstFailureAt == null || !now.isBefore(firstFailureAt.plus(policy.window()))) {
			failures = 0;
			firstFailureAt = now;
		}
		failures++;
		lastFailureAt = now;
		if (failures < policy.maxFailures()) {
			return false;
		}
		lockedUntil = now.plus(lockDuration(policy));
		lockouts++;
		lastLockoutAt = now;
		failures = 0;
		firstFailureAt = null;
		return true;
	}

	/** The next lock: the base duration doubled once per remembered lockout, never above the maximum. */
	private Duration lockDuration(LockoutProperties policy) {
		Duration d = policy.duration();
		for (int i = 0; i < lockouts && d.compareTo(policy.maxDuration()) < 0; i++) {
			d = d.multipliedBy(2);
		}
		return d.compareTo(policy.maxDuration()) > 0 ? policy.maxDuration() : d;
	}

	public Long getId() {
		return id;
	}

	public String getKind() {
		return kind;
	}

	public String getSubjectHash() {
		return subjectHash;
	}

	public String getIpHash() {
		return ipHash;
	}

	public int getFailures() {
		return failures;
	}

	public Instant getFirstFailureAt() {
		return firstFailureAt;
	}

	public Instant getLastFailureAt() {
		return lastFailureAt;
	}

	public Instant getLockedUntil() {
		return lockedUntil;
	}

	public int getLockouts() {
		return lockouts;
	}

	public Instant getLastLockoutAt() {
		return lastLockoutAt;
	}

	public Long getVersion() {
		return version;
	}
}
