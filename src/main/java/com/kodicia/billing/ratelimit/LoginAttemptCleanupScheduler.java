package com.kodicia.billing.ratelimit;

import com.kodicia.billing.shared.DatabaseFailures;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs {@link LoginAttemptCleanup} on a fixed delay ({@code kodicia.ratelimit.lockout.cleanup-interval-ms}). Created only
 * while {@code kodicia.ratelimit.lockout.cleanup-enabled} is true (off in tests, which call the clean-up directly).
 */
class LoginAttemptCleanupScheduler {

	private static final Logger log = LoggerFactory.getLogger(LoginAttemptCleanupScheduler.class);

	private final LoginAttemptCleanup cleanup;

	LoginAttemptCleanupScheduler(LoginAttemptCleanup cleanup) {
		this.cleanup = cleanup;
	}

	@Scheduled(fixedDelayString = "${kodicia.ratelimit.lockout.cleanup-interval-ms:3600000}")
	void run() {
		try {
			int removed = cleanup.deleteExpired();
			if (removed > 0) {
				log.info("Removed {} idle login attempt pair(s)", removed);
			}
		}
		catch (RuntimeException e) {
			// Never lets the scheduler thread die. An outage is one collapsed WARN, no stack trace; anything else is one
			// short line with the class name only.
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.report("login attempts cleanup", e);
			}
			else {
				log.warn("Login attempts cleanup failed: {}", e.getClass().getSimpleName());
			}
		}
	}
}
