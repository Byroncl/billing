package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.shared.DatabaseFailures;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.scheduling.annotation.Scheduled;

/** The cleanup job survives a database outage like the other schedulers: a collapsed WARN, no stack trace, resumes. */
class LoginAttemptCleanupSchedulerTest {

	static final String LEAK = "jdbc:postgresql://secret-host.internal:5432/billing?password=hunter2";

	private final ch.qos.logback.classic.Logger root = (ch.qos.logback.classic.Logger) LoggerFactory
			.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
	private final LoginAttemptCleanup cleanup = mock(LoginAttemptCleanup.class);
	private final LoginAttemptCleanupScheduler scheduler = new LoginAttemptCleanupScheduler(cleanup);

	@BeforeEach
	void attach() {
		DatabaseFailures.reporter().reset();
		appender.start();
		root.addAppender(appender);
	}

	@AfterEach
	void detach() {
		root.detachAppender(appender);
	}

	private List<ILoggingEvent> warnings() {
		return appender.list.stream().filter(e -> e.getLevel().isGreaterOrEqual(Level.WARN)).toList();
	}

	@Test
	void survivesAnOutageCollapsesItsWarningsAndResumes() {
		for (int tick = 0; tick < 50; tick++) {
			doThrow(new CannotGetJdbcConnectionException(LEAK, new SQLTransientConnectionException(LEAK))).when(cleanup)
					.deleteExpired();
			scheduler.run();
		}

		assertThat(warnings()).as("one collapsed warning for 50 failing ticks").hasSizeLessThanOrEqualTo(1);
		assertThat(warnings()).allSatisfy(e -> {
			assertThat(e.getThrowableProxy()).as("no stack trace").isNull();
			assertThat(e.getFormattedMessage()).doesNotContain("hunter2").doesNotContain("secret-host").doesNotContain("jdbc:");
		});

		doReturn(3).when(cleanup).deleteExpired();
		scheduler.run();
		verify(cleanup, times(51)).deleteExpired();
	}

	@Test
	void anyOtherFailureIsOneShortLineWithTheClassNameOnly() {
		doThrow(new IllegalStateException(LEAK)).when(cleanup).deleteExpired();

		scheduler.run();

		assertThat(warnings()).hasSize(1);
		assertThat(warnings().get(0).getFormattedMessage()).contains("IllegalStateException").doesNotContain("hunter2");
		assertThat(warnings().get(0).getThrowableProxy()).isNull();
	}

	@Test
	void runsOnAFixedDelayFromItsOwnIntervalProperty() throws Exception {
		Scheduled scheduled = LoginAttemptCleanupScheduler.class.getDeclaredMethod("run").getAnnotation(Scheduled.class);

		assertThat(scheduled.fixedDelayString()).contains("kodicia.ratelimit.lockout.cleanup-interval-ms");
	}
}
