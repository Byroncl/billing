package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.MutableClock;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** The cleanup deletes the pairs idle for longer than the retention (24 h) and nothing else. */
public class LoginAttemptCleanupTest extends LoginLockoutContextBase {

	static final Instant NOW = Instant.parse("2026-10-08T12:00:00Z");

	@Autowired
	LoginAttemptCleanup cleanup;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	MutableClock clock;

	@BeforeEach
	void reset() {
		clock.set(NOW);
		jdbc.update("delete from login_attempts");
	}

	@AfterEach
	void clean() {
		jdbc.update("delete from login_attempts");
	}

	private void row(String name, Instant lastFailure, Instant lockedUntil) {
		jdbc.update("insert into login_attempts (kind, subject_hash, ip_hash, failures, last_failure_at, locked_until, "
				+ "lockouts, version) values ('PLATFORM', ?, 'ip', 1, ?, ?, 0, 0)", name, Timestamp.from(lastFailure),
				lockedUntil == null ? null : Timestamp.from(lockedUntil));
	}

	private List<String> remaining() {
		return jdbc.queryForList("select subject_hash from login_attempts order by subject_hash", String.class);
	}

	@Test
	void removesOnlyThePairsIdleForLongerThanTheRetention() {
		row("old", NOW.minus(Duration.ofHours(25)), null);
		row("old-lock-expired-long-ago", NOW.minus(Duration.ofHours(30)), NOW.minus(Duration.ofHours(26)));
		row("recent", NOW.minus(Duration.ofHours(23)), null);
		row("just-inside", NOW.minus(Duration.ofHours(24)).plusSeconds(1), null);
		row("old-failure-recent-lock", NOW.minus(Duration.ofHours(25)), NOW.minus(Duration.ofHours(2)));
		row("old-failure-lock-still-running", NOW.minus(Duration.ofHours(25)), NOW.plus(Duration.ofMinutes(10)));

		int removed = cleanup.deleteExpired();

		assertThat(removed).isEqualTo(2);
		assertThat(remaining()).containsExactly("just-inside", "old-failure-lock-still-running", "old-failure-recent-lock",
				"recent");
	}

	@Test
	void theBoundaryIsExactlyTheRetention() {
		row("exact", NOW.minus(Duration.ofHours(24)), null);

		assertThat(cleanup.deleteExpired()).as("older than the retention, not equal to it").isZero();

		clock.advance(Duration.ofSeconds(1));
		assertThat(cleanup.deleteExpired()).isEqualTo(1);
	}

	@Test
	void anEmptyTableIsFine() {
		assertThat(cleanup.deleteExpired()).isZero();
	}
}
