package com.kodicia.billing.ratelimit;

import java.util.List;

/**
 * Runs one Lua script on the shared Redis and returns its integer-array answer. The only thing the {@link RedisRateLimiter}
 * needs from a Redis client, so tests drive the limiter with a scripted executor and production uses Lettuce
 * ({@link LettuceScriptExecutor}). Any failure (connection, timeout, protocol) is a {@link RuntimeException}.
 */
public interface RedisScriptExecutor {

	List<Long> eval(String script, List<String> keys, List<String> args);
}
