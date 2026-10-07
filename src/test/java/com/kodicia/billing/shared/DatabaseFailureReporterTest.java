package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** An outage must not flood the log: one WARN per source per interval, with a counter of what was collapsed. */
class DatabaseFailureReporterTest {

	private final ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory
			.getLogger("test.database-failure-reporter");
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
	private final AtomicLong nanos = new AtomicLong(1_000_000_000L);
	private final DatabaseFailureReporter reporter = new DatabaseFailureReporter(logger, nanos::get,
			Duration.ofSeconds(30));

	private static final String SECRET_MESSAGE = "jdbc:postgresql://secret-host:5432/db?password=hunter2 select 1";

	@BeforeEach
	void attach() {
		appender.start();
		logger.addAppender(appender);
		logger.setLevel(Level.DEBUG);
	}

	@AfterEach
	void detach() {
		logger.detachAppender(appender);
	}

	@Test
	void theFirstFailureIsLoggedAtOnceAsOneWarnWithoutStackTraceOrDriverText() {
		reporter.report("api-key lookup", new SQLTransientConnectionException(SECRET_MESSAGE));

		assertThat(appender.list).hasSize(1);
		ILoggingEvent event = appender.list.get(0);
		assertThat(event.getLevel()).isEqualTo(Level.WARN);
		assertThat(event.getThrowableProxy()).isNull();
		assertThat(event.getFormattedMessage()).contains("api-key lookup").contains("SQLTransientConnectionException")
				.doesNotContain("hunter2").doesNotContain("secret-host").doesNotContain("jdbc:");
	}

	@Test
	void repeatedFailuresInsideTheIntervalAreCollapsedAndCounted() {
		reporter.report("http", new SQLTransientConnectionException(SECRET_MESSAGE));
		for (int i = 0; i < 99; i++) {
			nanos.addAndGet(Duration.ofMillis(100).toNanos());
			reporter.report("http", new SQLTransientConnectionException(SECRET_MESSAGE));
		}
		assertThat(appender.list).hasSize(1);

		nanos.addAndGet(Duration.ofSeconds(31).toNanos());
		reporter.report("http", new SQLTransientConnectionException(SECRET_MESSAGE));

		assertThat(appender.list).hasSize(2);
		assertThat(appender.list.get(1).getFormattedMessage()).contains("99 similar failure(s) suppressed");
		assertThat(appender.list.get(1).getThrowableProxy()).isNull();

		nanos.addAndGet(Duration.ofSeconds(31).toNanos());
		reporter.report("http", new SQLTransientConnectionException(SECRET_MESSAGE));
		assertThat(appender.list).hasSize(3);
		assertThat(appender.list.get(2).getFormattedMessage()).doesNotContain("suppressed");
	}

	@Test
	void eachSourceHasItsOwnCollapseWindow() {
		reporter.report("outbox poll", new SQLTransientConnectionException("x"));
		reporter.report("http", new SQLTransientConnectionException("x"));
		reporter.report("outbox poll", new SQLTransientConnectionException("x"));

		assertThat(appender.list).hasSize(2);
		assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
				.anyMatch(m -> m.contains("outbox poll")).anyMatch(m -> m.contains("http"));
	}
}
