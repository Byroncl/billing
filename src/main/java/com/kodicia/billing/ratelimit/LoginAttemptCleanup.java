package com.kodicia.billing.ratelimit;

import java.time.Clock;

/**
 * Deletes the (account, address) pairs idle for longer than the retention ({@code kodicia.ratelimit.lockout.retention},
 * 24 h): the last failure AND the end of the last lock are both older than the cutoff, so a pair that is still locked,
 * or whose lock ended less than a retention ago, is kept. Deleting a row forgets its lockout memory too.
 */
public class LoginAttemptCleanup {

	private final LoginAttemptRepository repository;
	private final LockoutProperties policy;
	private final Clock clock;

	public LoginAttemptCleanup(LoginAttemptRepository repository, LockoutProperties policy, Clock clock) {
		this.repository = repository;
		this.policy = policy;
		this.clock = clock;
	}

	/** @return how many pairs were deleted */
	public int deleteExpired() {
		return repository.deleteIdleBefore(clock.instant().minus(policy.retention()));
	}
}
