package com.kodicia.billing.login;

import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.ratelimit.LoginLockout;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Routes a login to the adapter of its kind and, on success, issues the access token. */
@Service
public class LoginService {

	private final Map<LoginKind, LoginAdapter> adapters = new EnumMap<>(LoginKind.class);
	private final AccessTokenService tokens;
	private final LoginLockout lockout;

	@Autowired
	public LoginService(List<LoginAdapter> adapters, AccessTokenService tokens, LoginLockout lockout) {
		for (LoginAdapter adapter : adapters) {
			this.adapters.put(adapter.kind(), adapter);
		}
		this.tokens = tokens;
		this.lockout = lockout;
	}

	/** A service with no lockout (unit tests of the routing). */
	public LoginService(List<LoginAdapter> adapters, AccessTokenService tokens) {
		this(adapters, tokens, null);
	}

	/**
	 * Empty for every failure alike; the cause is never reported.
	 *
	 * <p>With the durable lockout active ({@link LoginLockout}): (1) the pair (kind, account, {@code remoteAddress}) is read
	 * WITHOUT a lock; (2) the credentials are ALWAYS verified exactly as without a lockout, so a locked pair costs the same
	 * BCrypt work as any other attempt; (3) a locked pair is answered empty (the caller's generic 401) even for a correct
	 * password, recording nothing; (4) otherwise a bad credential is recorded as a failure and a good one clears the pair.
	 * Any failure of the lockout store propagates (the standard 503): a login is never let through because it failed.
	 *
	 * @param remoteAddress the servlet container's remote address, never a forwarded header; null when unknown
	 */
	public Optional<IssuedAccessToken> login(LoginKind kind, String email, String password, String remoteAddress) {
		LoginAdapter adapter = adapters.get(kind);
		if (adapter == null) {
			KodiciaMetrics.loginFailure(kind.name().toLowerCase(Locale.ROOT));
			return Optional.empty();
		}
		boolean tracked = lockout != null && lockout.active();
		LoginLockout.Status status = tracked ? lockout.check(kind.name(), email, remoteAddress) : LoginLockout.Status.NONE;
		boolean locked = status == LoginLockout.Status.LOCKED;
		Optional<AuthenticatedPrincipal> principal = adapter.authenticate(email, password, !locked);
		if (locked) {
			KodiciaMetrics.loginFailure(kind.name().toLowerCase(Locale.ROOT));
			return Optional.empty();
		}
		if (principal.isEmpty()) {
			KodiciaMetrics.loginFailure(kind.name().toLowerCase(Locale.ROOT));
			if (tracked) {
				lockout.recordFailure(kind.name(), email, remoteAddress);
			}
			return Optional.empty();
		}
		if (status == LoginLockout.Status.TRACKED) {
			lockout.clear(kind.name(), email, remoteAddress);
		}
		return principal.map(tokens::issue);
	}

	/** Without a client address: the lockout cannot apply, so this is for callers that have none (tests). */
	public Optional<IssuedAccessToken> login(LoginKind kind, String email, String password) {
		return login(kind, email, password, null);
	}
}
