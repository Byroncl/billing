package com.kodicia.billing.ratelimit;

import java.util.Map;

/**
 * Counters per bucket name (see {@link RateLimitBuckets}): how many requests each bucket granted and how many it
 * rejected. The limiter writes them; the observability task reads them (it can wrap this interface in a metrics
 * registry without touching the limiter). Names are a fixed, low-cardinality set: never a subject.
 */
public interface RateLimitStats {

	/** A request was granted a token of {@code bucket}. */
	void recordAllowed(String bucket);

	/** {@code bucket} was empty for a request (it was rejected, whichever other buckets applied). */
	void recordLimited(String bucket);

	long allowed(String bucket);

	long limited(String bucket);

	/** An immutable copy of every counter seen so far. */
	Map<String, Counts> snapshot();

	record Counts(long allowed, long limited) {
	}
}
