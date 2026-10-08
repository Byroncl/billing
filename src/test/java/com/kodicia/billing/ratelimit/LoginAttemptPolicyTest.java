package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The lockout policy math on the entity, with explicit instants (no database, no Spring). */
class LoginAttemptPolicyTest {

	static final Instant T0 = Instant.parse("2026-10-08T10:00:00Z");
	static final LockoutProperties POLICY = LockoutProperties.defaults();

	private static LoginAttempt row() {
		return LoginAttempt.create("PLATFORM", "subject-hash", "ip-hash", T0);
	}

	private static boolean failN(LoginAttempt a, int times, Instant at) {
		boolean locked = false;
		for (int i = 0; i < times; i++) {
			locked = a.recordFailure(at, POLICY);
		}
		return locked;
	}

	@Test
	void theDefaultsAreFiveFailuresFifteenMinutesDoublingUpToAnHourRememberedForADay() {
		assertThat(POLICY.enabled()).isTrue();
		assertThat(POLICY.maxFailures()).isEqualTo(5);
		assertThat(POLICY.window()).isEqualTo(Duration.ofMinutes(15));
		assertThat(POLICY.duration()).isEqualTo(Duration.ofMinutes(15));
		assertThat(POLICY.maxDuration()).isEqualTo(Duration.ofHours(1));
		assertThat(POLICY.retention()).isEqualTo(Duration.ofHours(24));
	}

	@Test
	void fourFailuresDoNotLockAndTheFifthLocksForFifteenMinutes() {
		LoginAttempt a = row();

		assertThat(failN(a, 4, T0)).isFalse();
		assertThat(a.getFailures()).isEqualTo(4);
		assertThat(a.isLockedAt(T0)).isFalse();

		assertThat(a.recordFailure(T0.plusSeconds(1), POLICY)).as("the fifth failure starts the lock").isTrue();
		assertThat(a.getLockedUntil()).isEqualTo(T0.plusSeconds(1).plus(Duration.ofMinutes(15)));
		assertThat(a.getFailures()).as("the counter restarts").isZero();
		assertThat(a.getLockouts()).isEqualTo(1);
		assertThat(a.getLastLockoutAt()).isEqualTo(T0.plusSeconds(1));
		assertThat(a.isLockedAt(T0.plusSeconds(2))).isTrue();
	}

	@Test
	void failuresInsideTheWindowAddUpEvenWhenSpreadOut() {
		LoginAttempt a = row();
		for (int i = 0; i < 4; i++) {
			assertThat(a.recordFailure(T0.plus(Duration.ofMinutes(3L * i)), POLICY)).isFalse();
		}

		assertThat(a.recordFailure(T0.plus(Duration.ofMinutes(14)).plusSeconds(59), POLICY)).isTrue();
	}

	@Test
	void whenTheWindowElapsedTheCounterRestarts() {
		LoginAttempt a = row();
		failN(a, 4, T0);

		assertThat(a.recordFailure(T0.plus(Duration.ofMinutes(15)), POLICY)).isFalse();
		assertThat(a.getFailures()).as("a new window with this failure as its first").isEqualTo(1);
		assertThat(a.getFirstFailureAt()).isEqualTo(T0.plus(Duration.ofMinutes(15)));
		assertThat(a.getLockouts()).isZero();
		assertThat(failN(a, 3, T0.plus(Duration.ofMinutes(16)))).isFalse();
		assertThat(a.recordFailure(T0.plus(Duration.ofMinutes(17)), POLICY)).isTrue();
	}

	@Test
	void theLockEndsExactlyOnTime() {
		LoginAttempt a = row();
		failN(a, 5, T0);
		Instant end = a.getLockedUntil();

		assertThat(a.isLockedAt(end.minusNanos(1))).isTrue();
		assertThat(a.isLockedAt(end)).as("at the very end it is free again").isFalse();
		assertThat(a.isLockedAt(end.plusSeconds(1))).isFalse();
	}

	@Test
	void repeatedLockoutsDoubleTheDurationAndStopAtOneHour() {
		LoginAttempt a = row();
		Instant now = T0;
		long[] expectedMinutes = { 15, 30, 60, 60, 60 };
		for (long expected : expectedMinutes) {
			assertThat(failN(a, 5, now)).isTrue();
			assertThat(Duration.between(now, a.getLockedUntil())).isEqualTo(Duration.ofMinutes(expected));
			now = a.getLockedUntil();
		}
		assertThat(a.getLockouts()).isEqualTo(5);
	}

	@Test
	void aFailureWhileLockedIsIgnoredAndNeverExtendsTheLock() {
		LoginAttempt a = row();
		failN(a, 5, T0);
		Instant end = a.getLockedUntil();
		long version = a.getLockouts();

		assertThat(a.recordFailure(T0.plus(Duration.ofMinutes(5)), POLICY)).isFalse();
		assertThat(a.recordFailure(end.minusNanos(1), POLICY)).isFalse();

		assertThat(a.getLockedUntil()).isEqualTo(end);
		assertThat(a.getFailures()).isZero();
		assertThat(a.getLockouts()).isEqualTo(version);
	}

	@Test
	void theLockoutMemoryIsForgottenAfterTheRetentionWithoutLockouts() {
		LoginAttempt a = row();
		failN(a, 5, T0);
		failN(a, 5, a.getLockedUntil());
		assertThat(a.getLockouts()).isEqualTo(2);
		Instant lastLockout = a.getLastLockoutAt();

		// One minute short of the retention: still remembered (the next lock is the third: 60 minutes).
		Instant justBefore = lastLockout.plus(POLICY.retention()).minusSeconds(60);
		LoginAttempt remembered = copyOf(a);
		assertThat(failN(remembered, 5, justBefore)).isTrue();
		assertThat(Duration.between(justBefore, remembered.getLockedUntil())).isEqualTo(Duration.ofMinutes(60));

		// At the retention: forgotten, the next lock is a first one again (15 minutes).
		Instant after = lastLockout.plus(POLICY.retention());
		assertThat(failN(a, 5, after)).isTrue();
		assertThat(Duration.between(after, a.getLockedUntil())).isEqualTo(Duration.ofMinutes(15));
		assertThat(a.getLockouts()).isEqualTo(1);
	}

	/** An independent copy of the row state (same policy history) built by replaying the same failures. */
	private static LoginAttempt copyOf(LoginAttempt source) {
		LoginAttempt copy = row();
		failN(copy, 5, T0);
		failN(copy, 5, copy.getLockedUntil());
		assertThat(copy.getLockouts()).isEqualTo(source.getLockouts());
		return copy;
	}

	@Test
	void aCustomPolicyIsHonoured() {
		LockoutProperties custom = new LockoutProperties(true, 2, Duration.ofMinutes(1), Duration.ofSeconds(10),
				Duration.ofSeconds(25), Duration.ofHours(1), false, 1000);
		LoginAttempt a = row();

		assertThat(a.recordFailure(T0, custom)).isFalse();
		assertThat(a.recordFailure(T0, custom)).isTrue();
		assertThat(a.getLockedUntil()).isEqualTo(T0.plusSeconds(10));
		a.recordFailure(T0.plusSeconds(10), custom);
		a.recordFailure(T0.plusSeconds(10), custom);
		assertThat(a.getLockedUntil()).isEqualTo(T0.plusSeconds(30));
		a.recordFailure(T0.plusSeconds(30), custom);
		a.recordFailure(T0.plusSeconds(30), custom);
		assertThat(a.getLockedUntil()).as("capped at the maximum").isEqualTo(T0.plusSeconds(55));
	}
}
