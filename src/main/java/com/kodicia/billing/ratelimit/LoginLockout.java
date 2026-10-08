package com.kodicia.billing.ratelimit;

import com.kodicia.billing.shared.DatabaseFailures;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The durable login lockout of a (login kind, account, client address) pair, shared by both login adapters through
 * {@code LoginService}. Policy in {@link LoginAttempt}, table in {@code V22__login_attempts.sql}.
 *
 * <p><b>Flow</b> (see {@code LoginService}): {@link #check} reads the pair WITHOUT locking it; the normal credential
 * verification ALWAYS runs afterwards (a lock never skips the BCrypt work); a bad credential on an unlocked pair is
 * {@link #recordFailure recorded}, a good one {@link #clear clears} the pair.
 *
 * <p><b>Race safety.</b> A failure is recorded under a short row lock: the row is created lazily by {@code INSERT ... ON
 * CONFLICT DO NOTHING} followed by the locking select (like {@code gateway_rate_state}), so racing first failures end
 * with one row and no unique violation; the policy then runs on the LOCKED row, which re-checks whether the pair got
 * locked meanwhile (a late failure is ignored: exactly one lock however many failures arrive at once). The wait for the
 * lock is bounded by {@code kodicia.limits.lock-timeout-ms}.
 *
 * <p><b>Fail closed.</b> Unlike the in-memory limiter this NEVER lets a login through because its store failed: a
 * connection failure and a lock timeout are rethrown unchanged (the existing exception resolver answers the standard
 * 503), and any other unexpected failure becomes a connection-class failure (the same 503), logged at most once a minute
 * with the exception class name only. The transaction boundary is inside that guard so a failing commit is covered too.
 *
 * <p>Subjects are never stored or logged in clear: the e-mail (trimmed, lower-cased) and the client address are hashed
 * with the {@link SubjectHasher} (HMAC with the optional pepper), each under its own prefix.
 */
public class LoginLockout {

	private static final Logger log = LoggerFactory.getLogger(LoginLockout.class);
	private static final long LOG_INTERVAL_MS = 60_000L;

	/** What a pair looks like at the moment of the lock-free read. */
	public enum Status {
		/** No row: nothing recorded against this pair. */
		NONE,
		/** A row exists (failures recorded) but the pair is not locked. */
		TRACKED,
		/** The pair is locked right now. */
		LOCKED
	}

	private final LoginAttemptRepository repository;
	private final SubjectHasher hasher;
	private final LockoutProperties policy;
	private final boolean enabled;
	private final Clock clock;
	private final RateLimitStats stats;
	private final int lockTimeoutMillis;

	private TransactionOperations reads = TransactionOperations.withoutTransaction();
	private TransactionOperations writes = TransactionOperations.withoutTransaction();

	private boolean logged;
	private long lastLogMillis;
	private long suppressed;

	/**
	 * @param enabled both {@code kodicia.ratelimit.enabled} and {@code kodicia.ratelimit.lockout.enabled}
	 * @param lockTimeoutMillis the bounded wait for a pair row lock ({@code kodicia.limits.lock-timeout-ms})
	 */
	public LoginLockout(LoginAttemptRepository repository, SubjectHasher hasher, LockoutProperties policy,
			boolean enabled, Clock clock, RateLimitStats stats, int lockTimeoutMillis) {
		this.repository = repository;
		this.hasher = hasher;
		this.policy = policy;
		this.enabled = enabled;
		this.clock = clock;
		this.stats = stats;
		this.lockTimeoutMillis = lockTimeoutMillis;
	}

	/** Runs every store access in its own short transaction (read-only for the check). Called once by the wiring. */
	public LoginLockout transactional(PlatformTransactionManager transactionManager) {
		TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
		readOnly.setReadOnly(true);
		this.reads = readOnly;
		this.writes = new TransactionTemplate(transactionManager);
		return this;
	}

	/** True when the lockout applies (limiter ON and the lockout's own switch ON). */
	public boolean active() {
		return enabled;
	}

	/** Lock-free read of the pair. @throws RuntimeException the 503-mapped failures described above */
	public Status check(String kind, String email, String remoteAddress) {
		if (!enabled) {
			return Status.NONE;
		}
		String subject = subject(email);
		String ip = ip(remoteAddress);
		Instant now = clock.instant();
		Status status = guard(() -> reads.execute(tx -> {
			Optional<LoginAttemptRepository.Snapshot> found = repository.find(kind, subject, ip);
			if (found.isEmpty()) {
				return Status.NONE;
			}
			Instant lockedUntil = found.get().lockedUntil();
			return lockedUntil != null && now.isBefore(lockedUntil) ? Status.LOCKED : Status.TRACKED;
		}));
		if (status == Status.LOCKED) {
			stats.recordLimited(RateLimitBuckets.LOGIN_LOCKOUT);
		}
		else {
			stats.recordAllowed(RateLimitBuckets.LOGIN_LOCKOUT);
		}
		return status;
	}

	/** Records one failed attempt of an UNLOCKED pair (ignored when the pair got locked meanwhile). */
	public void recordFailure(String kind, String email, String remoteAddress) {
		if (!enabled) {
			return;
		}
		String subject = subject(email);
		String ip = ip(remoteAddress);
		// Whole microseconds: what the database keeps, so what is stored is exactly what was computed.
		Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
		Boolean started = guard(() -> writes.execute(tx -> {
			LoginAttempt attempt = repository.lock(kind, subject, ip, lockTimeoutMillis).orElseGet(() -> {
				repository.insertIfAbsent(kind, subject, ip, now);
				return repository.lock(kind, subject, ip, lockTimeoutMillis)
						.orElseThrow(() -> new IllegalStateException("The login attempt row cannot be created"));
			});
			return attempt.recordFailure(now, policy);
		}));
		if (Boolean.TRUE.equals(started)) {
			stats.recordAllowed(RateLimitBuckets.LOGIN_LOCKOUT_STARTED);
		}
	}

	/** Clears the pair after a successful login (deletes its row), unless it got locked meanwhile. */
	public void clear(String kind, String email, String remoteAddress) {
		if (!enabled) {
			return;
		}
		String subject = subject(email);
		String ip = ip(remoteAddress);
		Instant now = clock.instant();
		guard(() -> writes.execute(tx -> {
			repository.lock(kind, subject, ip, lockTimeoutMillis).ifPresent(attempt -> {
				if (!attempt.isLockedAt(now)) {
					repository.remove(attempt);
				}
			});
			return null;
		}));
	}

	private String subject(String email) {
		return hasher.hash("lockout:email:" + (email == null ? "" : email.strip().toLowerCase(Locale.ROOT)));
	}

	private String ip(String remoteAddress) {
		return hasher.hash("lockout:ip:" + (remoteAddress == null ? "unknown" : remoteAddress));
	}

	private <T> T guard(Supplier<T> work) {
		try {
			return work.get();
		}
		catch (RuntimeException e) {
			if (e instanceof PessimisticLockingFailureException || DatabaseFailures.isConnectionFailure(e)) {
				throw e;
			}
			reportUnexpected(e);
			// A connection-class failure on purpose: the shared resolver answers it with the standard 503.
			throw new DataAccessResourceFailureException("The login lockout store failed");
		}
	}

	/** At most one line a minute, class name only (never a message: it could carry the e-mail or the address). */
	private void reportUnexpected(RuntimeException failure) {
		long now = clock.millis();
		long omitted;
		synchronized (this) {
			if (logged && now - lastLogMillis < LOG_INTERVAL_MS) {
				suppressed++;
				return;
			}
			omitted = suppressed;
			suppressed = 0;
			logged = true;
			lastLogMillis = now;
		}
		String name = failure.getClass().getSimpleName().isEmpty() ? failure.getClass().getName()
				: failure.getClass().getSimpleName();
		if (omitted > 0) {
			log.warn("Login lockout store failed ({}): the login was answered 503 [{} similar failure(s) suppressed since "
					+ "the last line]", name, omitted);
		}
		else {
			log.warn("Login lockout store failed ({}): the login was answered 503", name);
		}
	}
}
