package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.shared.DatabaseFailures;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

/**
 * How the real lockout service treats a failing store (repository mocked, no Spring): connection failures and lock
 * timeouts are rethrown AS THEY ARE so the existing 503 mappings answer; any other failure becomes a connection-class
 * failure (also a 503: the lockout store fails CLOSED) and is logged at most once a minute with the class name only.
 */
class LoginLockoutFailureHandlingTest {

	static final String SECRET = "user@secret.example 203.0.113.9 hunter2";

	private final LoginAttemptRepository repository = mock(LoginAttemptRepository.class);
	private final MutableClock clock = new MutableClock(Instant.parse("2026-10-08T10:00:00Z"));
	private final InMemoryRateLimitStats stats = new InMemoryRateLimitStats();
	private final LoginLockout lockout = new LoginLockout(repository, new SubjectHasher(null),
			LockoutProperties.defaults(), true, clock, stats, 500);
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
	private final ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory
			.getLogger(LoginLockout.class);

	@BeforeEach
	void attach() {
		appender.start();
		logger.addAppender(appender);
	}

	@AfterEach
	void detach() {
		logger.detachAppender(appender);
	}

	@Test
	void aConnectionFailureIsRethrownUntouched() {
		CannotGetJdbcConnectionException down = new CannotGetJdbcConnectionException("down",
				new SQLTransientConnectionException("down"));
		when(repository.find(anyString(), anyString(), anyString())).thenThrow(down);

		assertThatThrownBy(() -> lockout.check("PLATFORM", "a@b.c", "1.2.3.4")).isSameAs(down);
	}

	@Test
	void aLockTimeoutIsRethrownUntouched() {
		CannotAcquireLockException timeout = new CannotAcquireLockException("timeout");
		when(repository.lock(anyString(), anyString(), anyString(), anyInt())).thenThrow(timeout);

		assertThatThrownBy(() -> lockout.recordFailure("PLATFORM", "a@b.c", "1.2.3.4"))
				.isInstanceOf(PessimisticLockingFailureException.class).isSameAs(timeout);
		assertThat(appender.list).as("a lock timeout is not an unexpected failure").isEmpty();
	}

	@Test
	void anyOtherFailureFailsClosedAsAConnectionClassFailureWithoutLeakingItsMessage() {
		when(repository.find(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException(SECRET));

		assertThatThrownBy(() -> lockout.check("PLATFORM", "a@b.c", "1.2.3.4"))
				.satisfies(e -> assertThat(DatabaseFailures.isConnectionFailure(e)).isTrue())
				.satisfies(e -> assertThat(e.getMessage()).doesNotContain("hunter2").doesNotContain("secret"));
	}

	@Test
	void anUnexpectedFailureIsLoggedOncePerMinuteWithTheClassNameOnly() {
		when(repository.find(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException(SECRET));

		for (int i = 0; i < 25; i++) {
			assertThatThrownBy(() -> lockout.check("PLATFORM", "user@secret.example", "203.0.113.9"));
		}
		List<ILoggingEvent> warnings = appender.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0).getThrowableProxy()).as("no stack trace").isNull();
		assertThat(warnings.get(0).getFormattedMessage()).contains("IllegalStateException").doesNotContain("hunter2")
				.doesNotContain("secret").doesNotContain("203.0.113.9");

		clock.advance(Duration.ofSeconds(61));
		assertThatThrownBy(() -> lockout.check("PLATFORM", "user@secret.example", "203.0.113.9"));

		List<ILoggingEvent> after = appender.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
		assertThat(after).hasSize(2);
		assertThat(after.get(1).getFormattedMessage()).contains("24 similar");
	}

	@Test
	void aRowThatCannotBeCreatedOrLockedFailsClosedToo() {
		when(repository.lock(anyString(), anyString(), anyString(), anyInt())).thenReturn(Optional.empty());
		when(repository.insertIfAbsent(anyString(), anyString(), anyString(), any())).thenReturn(false);

		assertThatThrownBy(() -> lockout.recordFailure("PLATFORM", "a@b.c", "1.2.3.4"))
				.satisfies(e -> assertThat(DatabaseFailures.isConnectionFailure(e)).isTrue());
	}

	@Test
	void anInactiveLockoutNeverTouchesTheStore() {
		LoginLockout off = new LoginLockout(repository, new SubjectHasher(null), LockoutProperties.defaults(), false,
				clock, stats, 500);

		assertThat(off.active()).isFalse();
		assertThat(off.check("PLATFORM", "a@b.c", "1.2.3.4")).isEqualTo(LoginLockout.Status.NONE);
		off.recordFailure("PLATFORM", "a@b.c", "1.2.3.4");
		off.clear("PLATFORM", "a@b.c", "1.2.3.4");
		org.mockito.Mockito.verifyNoInteractions(repository);
	}
}
