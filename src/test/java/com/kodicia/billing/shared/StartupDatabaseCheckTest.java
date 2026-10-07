package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** The boot-time probe: one clear, credential-free line when the database cannot be reached. */
class StartupDatabaseCheckTest {

	static final String PASSWORD = "hunter2-secret";

	private final ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory
			.getLogger(StartupDatabaseCheck.class);
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
	private final StartupDatabaseCheck check = new StartupDatabaseCheck();

	@BeforeEach
	void attach() {
		appender.start();
		logger.addAppender(appender);
	}

	@AfterEach
	void detach() {
		logger.detachAppender(appender);
	}

	private static HikariDataSource unreachable(String url) {
		// The no-arg constructor is lazy, as in Spring Boot: the pool starts on the first getConnection().
		HikariDataSource dataSource = new HikariDataSource();
		dataSource.setJdbcUrl(url);
		dataSource.setUsername("admin");
		dataSource.setPassword(PASSWORD);
		dataSource.setInitializationFailTimeout(500);
		dataSource.setConnectionTimeout(250);
		return dataSource;
	}

	@Test
	void anUnreachableDatabaseIsReportedOnceAndTheStartupAbortsWithoutDriverText() {
		HikariDataSource unreachable = unreachable(
				"jdbc:postgresql://admin:" + PASSWORD + "@127.0.0.1:1/billing?user=admin&password=" + PASSWORD);

		assertThatThrownBy(() -> check.postProcessAfterInitialization(unreachable, "dataSource"))
				.isInstanceOf(IllegalStateException.class).hasNoCause()
				.satisfies(e -> assertThat(e.getMessage()).doesNotContain(PASSWORD).doesNotContain("127.0.0.1"));

		assertThat(appender.list).hasSize(1);
		ILoggingEvent event = appender.list.get(0);
		assertThat(event.getLevel()).isEqualTo(Level.ERROR);
		assertThat(event.getThrowableProxy()).isNull();
		assertThat(event.getFormattedMessage()).contains("Cannot reach the database").contains("127.0.0.1:1")
				.contains("billing").doesNotContain(PASSWORD).doesNotContain("password");
	}

	@Test
	void theLoggedTargetNeverContainsUserInfoQueryOrParameters() {
		HikariDataSource unreachable = unreachable("jdbc:postgresql://user:" + PASSWORD
				+ "@127.0.0.1:1/some_db;sslpassword=" + PASSWORD + "?sslmode=require&password=" + PASSWORD);

		assertThatThrownBy(() -> check.postProcessAfterInitialization(unreachable, "dataSource"))
				.isInstanceOf(IllegalStateException.class);

		assertThat(appender.list).hasSize(1);
		assertThat(appender.list.get(0).getFormattedMessage()).contains("127.0.0.1:1/some_db")
				.doesNotContain(PASSWORD).doesNotContain("sslmode").doesNotContain("user:");
	}

	@Test
	void aReachableDatabaseAndOtherBeansPassUntouchedAndSilently() {
		HikariDataSource reachable = new HikariDataSource();
		reachable.setJdbcUrl("jdbc:h2:mem:startup-check;DB_CLOSE_DELAY=-1");
		reachable.setUsername("sa");
		try (reachable) {
			assertThat(check.postProcessAfterInitialization(reachable, "dataSource")).isSameAs(reachable);
		}
		Object other = new Object();
		assertThat(check.postProcessAfterInitialization(other, "other")).isSameAs(other);
		assertThat(appender.list).isEmpty();
	}
}
