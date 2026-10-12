package com.kodicia.billing.ratelimit;

import com.kodicia.billing.ratelimit.RateLimiterRegistry.Decision;
import com.kodicia.billing.ratelimit.RateLimiterRegistry.Probe;
import com.kodicia.billing.ratelimit.RedisRateLimitProperties.FailurePolicy;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The rate limiter whose buckets live in Redis, so every application instance draws from the same ones. Same token bucket,
 * same all-or-none rule over several buckets and same {@code Retry-After} as the in-memory {@link RateLimiterRegistry}; the
 * whole decision of a request is ONE Lua script call, which Redis runs atomically (so, unlike the in-memory version, there is
 * not even a window between taking and giving back). Time comes from Redis ({@code TIME}), so instances with different clocks
 * agree.
 *
 * <p><b>Units.</b> One token is {@value #UNITS_PER_TOKEN} units and a bucket refills {@code perMinute} units per elapsed
 * MICROsecond (the in-memory bucket uses nanoseconds), so {@code perMinute} tokens come back in exactly one minute and no
 * fraction of a token is lost; micro-units keep every value an exact integer below 2^53 (Lua numbers are doubles) even for
 * the largest accepted capacity of {@value TokenBucket#MAX_VALUE}.
 *
 * <p><b>Keys.</b> {@code <prefix>:<bucket>:<hashedSubject>}, a hash {@code u} (units) and {@code t} (last refill, Redis
 * microseconds) with a TTL equal to the time to refill from the current level to full: a full bucket carries no state (it is
 * the same as an absent one), exactly like the in-memory sweep. The subject is the same pepper-hashed value as in memory.
 *
 * <p><b>When Redis does not answer</b> (error, timeout, malformed answer): never an exception, never a failed request. The
 * bucket family decides ({@link FailurePolicy}): {@code LOCAL} (default) lets the in-process {@code fallback} limiter decide,
 * {@code CLOSED} refuses with a {@code Retry-After} of the backoff. After an error the limiter does not ask Redis again for
 * {@code backoff}, so a dead Redis costs one command timeout per backoff window instead of one per request. Errors and
 * fallbacks are counted ({@link #errors()}, {@link #fallbacks}) and logged at most once per minute, class name only.
 */
public class RedisRateLimiter implements RateLimiter {

	/** Units of one token (a minute in microseconds). */
	static final long UNITS_PER_TOKEN = 60_000_000L;

	/**
	 * KEYS: one per probe, the charged ones first. ARGV: mode ({@code acquire|charge|refund}), number of charged keys, number
	 * of check-only keys, then {@code perMinute, burst} per key. Returns {@code {allowed, longestWaitMicros, limited-flag per key}}.
	 */
	static final String SCRIPT = """
			local UNIT = 60000000
			local mode = ARGV[1]
			local nCharge = tonumber(ARGV[2])
			local nCheck = tonumber(ARGV[3])
			local n = nCharge + nCheck
			local time = redis.call('TIME')
			local now = tonumber(time[1]) * 1000000 + tonumber(time[2])

			local units, caps, rates, exists = {}, {}, {}, {}
			for i = 1, n do
			  local perMinute = tonumber(ARGV[4 + (i - 1) * 2])
			  local burst = tonumber(ARGV[5 + (i - 1) * 2])
			  local cap = burst * UNIT
			  local data = redis.call('HMGET', KEYS[i], 'u', 't')
			  local u = cap
			  if data[1] then
			    exists[i] = true
			    u = tonumber(data[1])
			    local elapsed = now - tonumber(data[2])
			    if elapsed > 0 then
			      local toFill = math.ceil(cap / perMinute)
			      u = math.min(cap, u + math.min(elapsed, toFill) * perMinute)
			    end
			  else
			    exists[i] = false
			  end
			  units[i], caps[i], rates[i] = u, cap, perMinute
			end

			local function wait(i)
			  if units[i] >= UNIT then return 0 end
			  return math.ceil((UNIT - units[i]) / rates[i])
			end

			local function store(i)
			  redis.call('HSET', KEYS[i], 'u', string.format('%.0f', units[i]), 't', string.format('%.0f', now))
			  local ttl = math.ceil(math.ceil((caps[i] - units[i]) / rates[i]) / 1000) + 1000
			  redis.call('PEXPIRE', KEYS[i], ttl)
			end

			if mode == 'refund' then
			  if exists[1] then
			    units[1] = math.min(caps[1], units[1] + UNIT)
			    store(1)
			  end
			  return {1, 0, 0}
			end

			if mode == 'charge' then
			  local w = wait(1)
			  if w == 0 then
			    units[1] = units[1] - UNIT
			    store(1)
			    return {1, 0, 0}
			  end
			  return {0, w, 1}
			end

			local result = {1, 0}
			local limitedAny = false
			local longest = 0
			local flags = {}
			for i = 1, n do
			  flags[i] = 0
			end
			for i = nCharge + 1, n do
			  local w = wait(i)
			  if w > 0 then
			    flags[i] = 1
			    limitedAny = true
			    if w > longest then longest = w end
			  end
			end
			for i = 1, nCharge do
			  local w = wait(i)
			  if w > 0 then
			    flags[i] = 1
			    limitedAny = true
			    if w > longest then longest = w end
			  end
			end
			if not limitedAny then
			  for i = 1, nCharge do
			    units[i] = units[i] - UNIT
			    store(i)
			  end
			end
			result[1] = limitedAny and 0 or 1
			result[2] = longest
			for i = 1, n do
			  result[2 + i] = flags[i]
			end
			return result
			""";

	private final RedisScriptExecutor redis;
	private final RateLimiter fallback;
	private final RateLimitStats stats;
	private final RedisRateLimitProperties properties;
	private final Clock clock;
	private final Consumer<String> warn;
	private final long backoffMillis;
	private final long warnIntervalMillis = 60_000;

	private final AtomicLong errors = new AtomicLong();
	private final AtomicLong localFallbacks = new AtomicLong();
	private final AtomicLong closedFallbacks = new AtomicLong();
	private volatile long degradedUntilMillis;

	private final Object warnLock = new Object();
	private boolean warned;
	private long lastWarnMillis;
	private long suppressed;

	public RedisRateLimiter(RedisScriptExecutor redis, RateLimiter fallback, RateLimitStats stats,
			RedisRateLimitProperties properties, Clock clock, Consumer<String> warn) {
		this.redis = redis;
		this.fallback = fallback;
		this.stats = stats;
		this.properties = properties;
		this.clock = clock;
		this.warn = warn;
		this.backoffMillis = properties.backoff().toMillis();
	}

	@Override
	public Decision acquire(List<Probe> charge, List<Probe> check) {
		if (isDegraded()) {
			return degradedAcquire(charge, check);
		}
		List<Probe> all = new ArrayList<>(charge);
		all.addAll(check);
		List<Long> answer;
		try {
			answer = run("acquire", charge.size(), check.size(), all, all.size() + 2);
		}
		catch (RuntimeException e) {
			failed(e);
			return degradedAcquire(charge, check);
		}
		if (answer.get(0) == 1L) {
			charge.forEach(p -> stats.recordAllowed(p.bucket()));
			return Decision.ALLOWED;
		}
		List<String> limited = new ArrayList<>();
		for (int i = 0; i < all.size(); i++) {
			if (answer.get(2 + i) == 1L) {
				limited.add(all.get(i).bucket());
			}
		}
		limited.forEach(stats::recordLimited);
		return new Decision(false, RateLimiterRegistry.retryAfterSeconds(Math.multiplyExact(answer.get(1), 1000L)),
				List.copyOf(limited));
	}

	@Override
	public boolean charge(Probe probe) {
		if (isDegraded()) {
			return degradedCharge(probe);
		}
		try {
			return run("charge", 1, 0, List.of(probe), 3).get(0) == 1L;
		}
		catch (RuntimeException e) {
			failed(e);
			return degradedCharge(probe);
		}
	}

	@Override
	public void refund(Probe probe) {
		if (isDegraded()) {
			fallback.refund(probe);
			return;
		}
		try {
			run("refund", 1, 0, List.of(probe), 2);
		}
		catch (RuntimeException e) {
			failed(e);
		}
	}

	/** Redis errors seen so far (each one opens the circuit for the backoff). */
	public long errors() {
		return errors.get();
	}

	/** Calls answered without Redis, by the policy that answered them. */
	public long fallbacks(FailurePolicy policy) {
		return (policy == FailurePolicy.CLOSED ? closedFallbacks : localFallbacks).get();
	}

	/** True while the circuit is open: calls are answered without asking Redis. */
	public boolean isDegraded() {
		return clock.millis() < degradedUntilMillis;
	}

	private List<Long> run(String mode, int charged, int checked, List<Probe> probes, int expectedSize) {
		List<String> keys = new ArrayList<>(probes.size());
		List<String> args = new ArrayList<>(3 + probes.size() * 2);
		args.add(mode);
		args.add(Integer.toString(charged));
		args.add(Integer.toString(checked));
		for (Probe probe : probes) {
			keys.add(properties.keyPrefix() + ":" + probe.bucket() + ":" + probe.subjectHash());
			args.add(Integer.toString(probe.perMinute()));
			args.add(Integer.toString(probe.burst()));
		}
		List<Long> answer = redis.eval(SCRIPT, keys, args);
		if (answer == null || answer.size() < expectedSize || answer.stream().anyMatch(v -> v == null)
				|| (answer.get(0) != 0L && answer.get(0) != 1L)) {
			throw new IllegalStateException("Unexpected answer from the rate limit script");
		}
		return answer;
	}

	private Decision degradedAcquire(List<Probe> charge, List<Probe> check) {
		List<String> closed = closedBuckets(charge, check);
		if (!closed.isEmpty()) {
			closedFallbacks.incrementAndGet();
			closed.forEach(stats::recordLimited);
			return new Decision(false, retryAfterBackoff(), closed);
		}
		localFallbacks.incrementAndGet();
		return fallback.acquire(charge, check);
	}

	private boolean degradedCharge(Probe probe) {
		if (properties.policyFor(probe.bucket()) == FailurePolicy.CLOSED) {
			closedFallbacks.incrementAndGet();
			return false;
		}
		localFallbacks.incrementAndGet();
		return fallback.charge(probe);
	}

	private List<String> closedBuckets(List<Probe> charge, List<Probe> check) {
		List<String> closed = new ArrayList<>();
		for (List<Probe> probes : List.of(charge, check)) {
			for (Probe probe : probes) {
				if (properties.policyFor(probe.bucket()) == FailurePolicy.CLOSED && !closed.contains(probe.bucket())) {
					closed.add(probe.bucket());
				}
			}
		}
		return List.copyOf(closed);
	}

	private long retryAfterBackoff() {
		return RateLimiterRegistry.retryAfterSeconds(Math.multiplyExact(backoffMillis, 1_000_000L));
	}

	private void failed(RuntimeException failure) {
		errors.incrementAndGet();
		degradedUntilMillis = clock.millis() + backoffMillis;
		String line = null;
		synchronized (warnLock) {
			long now = clock.millis();
			if (warned && now - lastWarnMillis < warnIntervalMillis) {
				suppressed++;
			}
			else {
				String name = failure.getClass().getSimpleName().isEmpty() ? failure.getClass().getName()
						: failure.getClass().getSimpleName();
				line = "Redis rate limiter unavailable (" + name + "): degraded for " + properties.backoff()
						+ ", the per-bucket failure policy applies"
						+ (suppressed > 0 ? " [" + suppressed + " similar failure(s) suppressed since the last line]" : "");
				suppressed = 0;
				warned = true;
				lastWarnMillis = now;
			}
		}
		if (line != null) {
			warn.accept(line);
		}
	}
}
