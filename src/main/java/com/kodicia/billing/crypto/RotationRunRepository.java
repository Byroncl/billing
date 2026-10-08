package com.kodicia.billing.crypto;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface RotationRunRepository extends JpaRepository<RotationRun, Long> {

	/** The most recent run of any state. */
	Optional<RotationRun> findFirstByOrderByIdDesc();

	/** The run that holds the single active slot, if any. */
	Optional<RotationRun> findFirstByActiveMarkerIsNotNull();

	boolean existsByActiveMarkerIsNotNull();

	/**
	 * The active run under a row lock (JPQL on purpose: the lock timeout hint applies to entity queries). A batch in flight holds
	 * the same row, so this waits at most the hint's 10 s for it to commit, then fails with the usual lock-timeout answer.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "10000"))
	@Query("select r from RotationRun r where r.activeMarker is not null")
	Optional<RotationRun> lockActive();

	/** One run by id under a row lock (same lock timeout as {@link #lockActive}). */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "10000"))
	@Query("select r from RotationRun r where r.id = :id")
	Optional<RotationRun> lockById(@org.springframework.data.repository.query.Param("id") Long id);
}
