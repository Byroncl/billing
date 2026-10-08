package com.kodicia.billing.transactions.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** A provider rate limit is logged once per window per gateway, as a short WARN line with nothing but fixed text and ids. */
class ProviderRateLimitLogTest {

	static final Instant T0 = Instant.parse("2026-10-07T10:00:00Z");

	private final MutableClock clock = new MutableClock(T0);
	private final ProviderRateLimitLog log = new ProviderRateLimitLog(clock);
	private final Logger logger = (Logger) LoggerFactory.getLogger(ProviderRateLimitLog.class);
	private ListAppender<ILoggingEvent> appender;

	@BeforeEach
	void attach() {
		appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
	}

	@AfterEach
	void detach() {
		logger.detachAppender(appender);
	}

	private List<String> lines() {
		return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
	}

	@Test
	void theFirstAnswerIsLoggedAtWarnAndRepeatsInsideTheWindowAreCollapsed() {
		log.report(7L, "link creation");
		clock.advance(Duration.ofSeconds(10));
		log.report(7L, "link creation");
		clock.advance(Duration.ofSeconds(49));
		log.report(7L, "status query");

		assertThat(appender.list).hasSize(1);
		assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
		assertThat(lines().get(0)).contains("rate limit").contains("7").contains("link creation");
		assertThat(appender.list.get(0).getThrowableProxy()).isNull();
	}

	@Test
	void afterTheWindowTheNextLineSaysHowManyWereSuppressed() {
		log.report(7L, "link creation");
		log.report(7L, "link creation");
		log.report(7L, "link creation");
		clock.advance(ProviderRateLimitLog.WINDOW);
		log.report(7L, "status query");

		assertThat(appender.list).hasSize(2);
		assertThat(lines().get(1)).contains("2 similar").contains("status query");
		clock.advance(Duration.ofSeconds(1));
		log.report(7L, "status query");
		assertThat(appender.list).as("a new window started").hasSize(2);
	}

	@Test
	void eachGatewayHasItsOwnWindow() {
		log.report(1L, "link creation");
		log.report(2L, "link creation");
		log.report(1L, "link creation");

		assertThat(appender.list).hasSize(2);
		assertThat(ProviderRateLimitLog.WINDOW).isEqualTo(Duration.ofSeconds(60));
	}
}
