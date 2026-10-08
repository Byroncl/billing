package com.kodicia.billing.ratelimit;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Thread-safe in-memory {@link RateLimitStats}: two lock-free counters per bucket name. */
public final class InMemoryRateLimitStats implements RateLimitStats {

	/** The names are a fixed set; this only stops a buggy caller from growing the map without bound. */
	private static final int MAX_NAMES = 256;

	private final Map<String, Cell> cells = new ConcurrentHashMap<>();

	@Override
	public void recordAllowed(String bucket) {
		Cell cell = cell(bucket);
		if (cell != null) {
			cell.allowed.increment();
		}
	}

	@Override
	public void recordLimited(String bucket) {
		Cell cell = cell(bucket);
		if (cell != null) {
			cell.limited.increment();
		}
	}

	@Override
	public long allowed(String bucket) {
		Cell cell = cells.get(bucket);
		return cell == null ? 0 : cell.allowed.sum();
	}

	@Override
	public long limited(String bucket) {
		Cell cell = cells.get(bucket);
		return cell == null ? 0 : cell.limited.sum();
	}

	@Override
	public Map<String, Counts> snapshot() {
		Map<String, Counts> copy = new TreeMap<>();
		cells.forEach((name, cell) -> copy.put(name, new Counts(cell.allowed.sum(), cell.limited.sum())));
		return Collections.unmodifiableMap(copy);
	}

	/** Forgets every counter (tests). */
	public void reset() {
		cells.clear();
	}

	private Cell cell(String bucket) {
		Cell cell = cells.get(bucket);
		if (cell == null && cells.size() < MAX_NAMES) {
			cell = cells.computeIfAbsent(bucket, name -> new Cell());
		}
		return cell;
	}

	private static final class Cell {
		final LongAdder allowed = new LongAdder();
		final LongAdder limited = new LongAdder();
	}
}
