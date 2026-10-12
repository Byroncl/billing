package com.kodicia.billing.ratelimit;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCredentials;
import io.lettuce.core.RedisCredentialsProvider;
import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.ArrayList;
import java.util.List;

/**
 * Lettuce behind the {@link RedisScriptExecutor} port: ONE shared, thread-safe connection that is opened on first use (a
 * Redis that is down at startup never stops the application) and re-opened by Lettuce itself after a drop. Commands are
 * rejected immediately while disconnected instead of piling up, and every command has a short timeout, so an unavailable
 * Redis turns into a quick exception that the limiter handles. The script runs by {@code EVALSHA} and is loaded again when Redis
 * lost it ({@code NOSCRIPT}: restart or flush).
 */
public class LettuceScriptExecutor implements RedisScriptExecutor, AutoCloseable {

	private final RedisClient client;
	private final RedisRateLimitProperties properties;
	private final RedisURI uri;

	private volatile StatefulRedisConnection<String, String> connection;
	private volatile String sha;

	public LettuceScriptExecutor(RedisRateLimitProperties properties) {
		this.properties = properties;
		RedisURI parsed = RedisURI.create(properties.url());
		if (!properties.password().isBlank()) {
			char[] password = properties.password().toCharArray();
			parsed.setCredentialsProvider(RedisCredentialsProvider.from(() -> RedisCredentials.just((String) null, password)));
		}
		parsed.setTimeout(properties.commandTimeout());
		this.uri = parsed;
		this.client = RedisClient.create();
		this.client.setOptions(ClientOptions.builder().autoReconnect(true)
				.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
				.socketOptions(SocketOptions.builder().connectTimeout(properties.connectTimeout()).build())
				.timeoutOptions(TimeoutOptions.enabled(properties.commandTimeout())).build());
	}

	@Override
	public List<Long> eval(String script, List<String> keys, List<String> args) {
		RedisCommands<String, String> commands = connection().sync();
		String[] keyArray = keys.toArray(String[]::new);
		String[] argArray = args.toArray(String[]::new);
		List<?> raw;
		try {
			raw = commands.evalsha(digest(commands, script), ScriptOutputType.MULTI, keyArray, argArray);
		}
		catch (RedisNoScriptException e) {
			sha = null;
			raw = commands.evalsha(digest(commands, script), ScriptOutputType.MULTI, keyArray, argArray);
		}
		List<Long> answer = new ArrayList<>(raw.size());
		for (Object value : raw) {
			answer.add(value instanceof Number number ? number.longValue() : null);
		}
		return answer;
	}

	private String digest(RedisCommands<String, String> commands, String script) {
		String known = sha;
		if (known == null) {
			known = commands.scriptLoad(script);
			sha = known;
		}
		return known;
	}

	private StatefulRedisConnection<String, String> connection() {
		StatefulRedisConnection<String, String> current = connection;
		if (current != null && current.isOpen()) {
			return current;
		}
		synchronized (this) {
			current = connection;
			if (current == null || !current.isOpen()) {
				current = client.connect(uri);
				current.setTimeout(properties.commandTimeout());
				connection = current;
				sha = null;
			}
			return current;
		}
	}

	@Override
	public void close() {
		StatefulRedisConnection<String, String> current = connection;
		if (current != null) {
			current.close();
		}
		client.shutdown();
	}
}
