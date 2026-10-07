package com.kodicia.billing.shared;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.slf4j.Logger;

/**
 * Logs a database connection failure as ONE short WARN line, without stack trace and without the driver message
 * (which can carry host, URL or credentials), and collapses repeats so an outage does not flood the log: per source
 * (for example {@code "outbox poll"} or {@code "http"}) at most one line per interval, and the next line says how many
 * failures were suppressed meanwhile.
 */
public final class DatabaseFailureReporter {

	private final Logger logger;
	private final LongSupplier nanoClock;
	private final long intervalNanos;
	private final Map<String, Window> windows = new ConcurrentHashMap<>();

	public DatabaseFailureReporter(Logger logger, LongSupplier nanoClock, Duration interval) {
		this.logger = logger;
		this.nanoClock = nanoClock;
		this.intervalNanos = interval.toNanos();
	}

	/** Logs {@code failure} for {@code source} unless a line for that source was already logged inside the interval. */
	public void report(String source, Throwable failure) {
		long now = nanoClock.getAsLong();
		Window window = windows.computeIfAbsent(source, key -> new Window());
		long suppressed;
		synchronized (window) {
			if (window.logged && now - window.lastLogNanos < intervalNanos) {
				window.suppressed++;
				return;
			}
			suppressed = window.suppressed;
			window.suppressed = 0;
			window.logged = true;
			window.lastLogNanos = now;
		}
		String chain = DatabaseFailures.describe(failure);
		if (suppressed > 0) {
			logger.warn("Database connection failure in {}: {} [{} similar failure(s) suppressed since the last line]",
					source, chain, suppressed);
		}
		else {
			logger.warn("Database connection failure in {}: {}", source, chain);
		}
	}

	/** Forgets what was logged (for tests). */
	public void reset() {
		windows.clear();
	}

	private static final class Window {
		boolean logged;
		long lastLogNanos;
		long suppressed;
	}
}
