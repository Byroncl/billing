package com.kodicia.billing.ratelimit;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The in-memory buckets of one application instance, keyed by {@code bucketName ":" hashedSubject} (the subject is
 * ALWAYS the output of {@link SubjectHasher}: the registry never sees or stores a clear subject).
 *
 * <p><b>Several buckets, all or none.</b> {@link #acquire} takes one token from EVERY bucket of the request or from none
 * of them: buckets are consumed one by one and, when one is empty, the tokens already taken are given back, so a
 * rejected request never drains the other buckets (a flood of rejected requests cannot starve the per-address bucket
 * of someone else that shares one of the subjects). The window between taking and giving back is a few instructions;
 * the worst effect of a race inside it is one spurious rejection at the very edge of a bucket, never an extra grant.
 * The {@code check} buckets are only looked at, never consumed nor created ({@code merchant-invalid-ip}: charged later,
 * only when the request turns out to be an authentication failure).
 *
 * <p><b>Memory.</b> A bucket that is full again carries no state (it is identical to a new one), so the scheduled
 * {@link #sweep()} drops exactly those and loses nothing. The hard cap {@link #maxEntries()} bounds the map against
 * floods of unique subjects: when a NEW key would exceed it, a batch of 10% of the cap is evicted first, full buckets
 * before buckets with real state and, within each group, the least recently used first; the current request is then
 * evaluated normally against its own (new) bucket. Size can exceed the cap only by the number of requests that pass the
 * check at the same instant (each thread adds at most one entry per call). At about 250 bytes per bucket the default of
 * 50 000 is roughly 12 MB.
 *
 * <p>Extension point for the durable login lockout (T36b): it only needs {@link Probe}s with its own bucket name (the
 * name is a free string; add a constant to {@link RateLimitBuckets}) and {@link #acquire}.
 */
public class RateLimiterRegistry implements RateLimiter {

	/** Seconds: the {@code Retry-After} header is never below this... */
	static final long MIN_RETRY_AFTER_SECONDS = 1;
	/** ...nor above this. */
	static final long MAX_RETRY_AFTER_SECONDS = 3600;

	/** One bucket a request wants a token from: its name, the HASHED subject and the configured rate and burst. */
	public record Probe(String bucket, String subjectHash, int perMinute, int burst) {

		String key() {
			return bucket + ":" + subjectHash;
		}
	}

	/** The outcome: {@code retryAfterSeconds} (1..3600) and {@code limitedBuckets} are meaningful only when rejected. */
	public record Decision(boolean allowed, long retryAfterSeconds, List<String> limitedBuckets) {

		static final Decision ALLOWED = new Decision(true, 0, List.of());
	}

	private final Clock clock;
	private final int maxEntries;
	private final RateLimitStats stats;
	private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();
	private final ReentrantLock evictionLock = new ReentrantLock();

	public RateLimiterRegistry(Clock clock, int maxEntries, RateLimitStats stats) {
		if (maxEntries < 2) {
			throw new IllegalArgumentException("maxEntries must be at least 2");
		}
		this.clock = clock;
		this.maxEntries = maxEntries;
		this.stats = stats;
	}

	/** Whole seconds to wait for {@code nanos}, rounded up, within 1 and 3600. */
	public static long retryAfterSeconds(long nanos) {
		long seconds = nanos <= 0 ? 0 : Math.floorDiv(nanos, 1_000_000_000L) + (nanos % 1_000_000_000L == 0 ? 0 : 1);
		return Math.min(MAX_RETRY_AFTER_SECONDS, Math.max(MIN_RETRY_AFTER_SECONDS, seconds));
	}

	/**
	 * Takes one token from every {@code charge} bucket (created on first use) provided that every {@code charge} and
	 * {@code check} bucket has one; otherwise takes nothing. The retry delay is the longest wait among the empty buckets.
	 */
	@Override
	public Decision acquire(List<Probe> charge, List<Probe> check) {
		long longestWait = 0;
		List<String> limited = new ArrayList<>();
		for (Probe probe : check) {
			long wait = peek(probe);
			if (wait > 0) {
				limited.add(probe.bucket());
				longestWait = Math.max(longestWait, wait);
			}
		}
		if (!limited.isEmpty()) {
			// Rejected by a check-only bucket: nothing is created or consumed; still report every empty bucket.
			for (Probe probe : charge) {
				long wait = peek(probe);
				if (wait > 0) {
					limited.add(probe.bucket());
					longestWait = Math.max(longestWait, wait);
				}
			}
			return reject(limited, longestWait);
		}
		List<TokenBucket> taken = new ArrayList<>(charge.size());
		List<String> takenNames = new ArrayList<>(charge.size());
		for (Probe probe : charge) {
			TokenBucket bucket = bucketFor(probe);
			long wait = limited.isEmpty() ? bucket.tryConsume() : bucket.nanosUntilAvailable();
			if (wait == 0) {
				if (limited.isEmpty()) {
					taken.add(bucket);
					takenNames.add(probe.bucket());
				}
			}
			else {
				limited.add(probe.bucket());
				longestWait = Math.max(longestWait, wait);
			}
		}
		if (limited.isEmpty()) {
			takenNames.forEach(stats::recordAllowed);
			return Decision.ALLOWED;
		}
		taken.forEach(TokenBucket::refund);
		return reject(limited, longestWait);
	}

	/** Takes one token if there is one (no decision, no rollback): the late charge of {@code merchant-invalid-ip}. */
	@Override
	public boolean charge(Probe probe) {
		return bucketFor(probe).tryConsume() == 0;
	}

	/** Gives one token back to the bucket if it still exists (never above its capacity). */
	@Override
	public void refund(Probe probe) {
		TokenBucket bucket = buckets.get(probe.key());
		if (bucket != null) {
			bucket.refund();
		}
	}

	/**
	 * Drops every bucket that is full again (it holds no state) and returns how many went. A request that races with
	 * the removal may lose at most one token of accounting on a bucket that was a moment away from being forgotten.
	 */
	public int sweep() {
		int removed = 0;
		for (String key : buckets.keySet()) {
			boolean[] gone = { false };
			buckets.computeIfPresent(key, (k, bucket) -> {
				if (bucket.isFull()) {
					gone[0] = true;
					return null;
				}
				return bucket;
			});
			if (gone[0]) {
				removed++;
			}
		}
		return removed;
	}

	public int size() {
		return buckets.size();
	}

	public int maxEntries() {
		return maxEntries;
	}

	/** Forgets every bucket (tests, or an operator reset). */
	public void clear() {
		buckets.clear();
	}

	/** The live keys (bucket name and hashed subject): a hook for tests to prove no clear subject is ever stored. */
	Set<String> keys() {
		return new TreeSet<>(buckets.keySet());
	}

	private Decision reject(List<String> limited, long longestWait) {
		limited.forEach(stats::recordLimited);
		return new Decision(false, retryAfterSeconds(longestWait), List.copyOf(limited));
	}

	/** Nanoseconds until the bucket has a token; an unknown bucket is full, hence 0 (and it is not created). */
	private long peek(Probe probe) {
		TokenBucket bucket = buckets.get(probe.key());
		return bucket == null ? 0 : bucket.nanosUntilAvailable();
	}

	private TokenBucket bucketFor(Probe probe) {
		String key = probe.key();
		TokenBucket bucket = buckets.get(key);
		if (bucket != null) {
			return bucket;
		}
		if (buckets.size() >= maxEntries) {
			evict();
		}
		return buckets.computeIfAbsent(key, k -> new TokenBucket(probe.burst(), probe.perMinute(), clock));
	}

	/** Frees 10% of the cap: full buckets first, then the least recently used. Blocking, so the cap holds. */
	private void evict() {
		evictionLock.lock();
		try {
			if (buckets.size() < maxEntries) {
				return; // another thread already made room
			}
			List<Candidate> candidates = new ArrayList<>(buckets.size());
			for (Map.Entry<String, TokenBucket> entry : buckets.entrySet()) {
				TokenBucket bucket = entry.getValue();
				candidates.add(new Candidate(entry.getKey(), bucket, bucket.isFull(), bucket.lastTouchedNanos()));
			}
			candidates.sort(Comparator.comparing((Candidate c) -> !c.full()).thenComparingLong(Candidate::touched));
			int batch = Math.max(1, maxEntries / 10);
			for (int i = 0; i < batch && i < candidates.size(); i++) {
				Candidate candidate = candidates.get(i);
				buckets.remove(candidate.key(), candidate.bucket());
			}
		}
		finally {
			evictionLock.unlock();
		}
	}

	private record Candidate(String key, TokenBucket bucket, boolean full, long touched) {
	}
}
