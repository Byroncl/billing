package com.kodicia.billing.ratelimit;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Access to the {@link LoginAttempt} rows. The row lock is a JPQL {@code PESSIMISTIC_WRITE} with the
 * {@code jakarta.persistence.lock.timeout} hint on purpose, exactly like {@code GatewayRateStateRepository}: Hibernate
 * applies the hint to JPQL queries only (a native {@code select ... for update} ignored it on PostgreSQL and waited
 * without bound). The plain read is a SCALAR query: it never loads (or caches) the entity, so it can never be stale when
 * the locking read of the same request comes later.
 */
@Repository
public class LoginAttemptRepository {

	private static final String LOCK_TIMEOUT = "jakarta.persistence.lock.timeout";

	@PersistenceContext
	private EntityManager entityManager;

	/** What the lock-free read of a pair returns: the end of its lock, or null while it is not locked. */
	public record Snapshot(Instant lockedUntil) {
	}

	/** Reads the pair WITHOUT locking it. Empty when the pair has no row. */
	@Transactional(readOnly = true)
	public Optional<Snapshot> find(String kind, String subjectHash, String ipHash) {
		List<Instant> rows = entityManager.createQuery("select a.lockedUntil from LoginAttempt a where a.kind = :kind "
				+ "and a.subjectHash = :subject and a.ipHash = :ip", Instant.class).setParameter("kind", kind)
				.setParameter("subject", subjectHash).setParameter("ip", ipHash).getResultList();
		return rows.isEmpty() ? Optional.empty() : Optional.of(new Snapshot(rows.get(0)));
	}

	/**
	 * Locks the pair row and returns it, or empty when it does not exist yet.
	 *
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the lock cannot be taken within the timeout
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<LoginAttempt> lock(String kind, String subjectHash, String ipHash, int timeoutMillis) {
		return entityManager.createQuery("select a from LoginAttempt a where a.kind = :kind and a.subjectHash = :subject "
				+ "and a.ipHash = :ip", LoginAttempt.class).setParameter("kind", kind).setParameter("subject", subjectHash)
				.setParameter("ip", ipHash).setLockMode(LockModeType.PESSIMISTIC_WRITE).setHint(LOCK_TIMEOUT, timeoutMillis)
				.getResultList().stream().findFirst();
	}

	/**
	 * Creates the row when it does not exist ({@code ON CONFLICT DO NOTHING}: losing the creation race is a no-op, never a
	 * unique violation, so the caller's transaction is never left aborted).
	 *
	 * @return true when this call created the row
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean insertIfAbsent(String kind, String subjectHash, String ipHash, Instant now) {
		return entityManager.createNativeQuery("insert into login_attempts (kind, subject_hash, ip_hash, failures, "
				+ "last_failure_at, lockouts, version) values (:kind, :subject, :ip, 0, :now, 0, 0) on conflict do nothing")
				.setParameter("kind", kind).setParameter("subject", subjectHash).setParameter("ip", ipHash)
				.setParameter("now", now.atOffset(ZoneOffset.UTC)).executeUpdate() == 1;
	}

	/** Removes a row the caller holds the lock of. */
	@Transactional(propagation = Propagation.MANDATORY)
	public void remove(LoginAttempt attempt) {
		entityManager.remove(attempt);
	}

	/** Deletes the pairs idle since before {@code cutoff}; returns how many. */
	@Transactional
	public int deleteIdleBefore(Instant cutoff) {
		return entityManager.createQuery("delete from LoginAttempt a where a.lastFailureAt < :cutoff "
				+ "and (a.lockedUntil is null or a.lockedUntil < :cutoff)").setParameter("cutoff", cutoff).executeUpdate();
	}
}
