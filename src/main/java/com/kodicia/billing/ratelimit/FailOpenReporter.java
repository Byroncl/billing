package com.kodicia.billing.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;

/**
 * Reports that the limiter failed internally and let a request through: at most one line per interval (a minute), with
 * the exception CLASS name only. Never the message (it could carry a subject) and never a stack trace; the line after a
 * quiet interval says how many failures were suppressed meanwhile.
 */
public class FailOpenReporter {

	private final Consumer<String> sink;
	private final Clock clock;
	private final long intervalNanos;

	private boolean reported;
	private long lastReportNanos;
	private long suppressed;

	public FailOpenReporter(Consumer<String> sink, Clock clock, Duration interval) {
		this.sink = sink;
		this.clock = clock;
		this.intervalNanos = interval.toNanos();
	}

	public void report(Throwable failure) {
		String line;
		synchronized (this) {
			long now = nanos();
			if (reported && now - lastReportNanos < intervalNanos) {
				suppressed++;
				return;
			}
			String name = failure.getClass().getSimpleName().isEmpty() ? failure.getClass().getName()
					: failure.getClass().getSimpleName();
			line = "Rate limiter failed open (" + name + "): the request was served without limits"
					+ (suppressed > 0 ? " [" + suppressed + " similar failure(s) suppressed since the last line]" : "");
			suppressed = 0;
			reported = true;
			lastReportNanos = now;
		}
		sink.accept(line);
	}

	private long nanos() {
		Instant instant = clock.instant();
		return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
	}
}
