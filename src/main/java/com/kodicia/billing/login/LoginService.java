package com.kodicia.billing.login;

import com.kodicia.billing.observability.KodiciaMetrics;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Routes a login to the adapter of its kind and, on success, issues the access token. */
@Service
public class LoginService {

	private final Map<LoginKind, LoginAdapter> adapters = new EnumMap<>(LoginKind.class);
	private final AccessTokenService tokens;

	public LoginService(List<LoginAdapter> adapters, AccessTokenService tokens) {
		for (LoginAdapter adapter : adapters) {
			this.adapters.put(adapter.kind(), adapter);
		}
		this.tokens = tokens;
	}

	/** Empty for every failure alike; the cause is never reported. */
	public Optional<IssuedAccessToken> login(LoginKind kind, String email, String password) {
		LoginAdapter adapter = adapters.get(kind);
		if (adapter == null) {
			KodiciaMetrics.loginFailure(kind.name().toLowerCase(Locale.ROOT));
			return Optional.empty();
		}
		Optional<IssuedAccessToken> issued = adapter.authenticate(email, password).map(tokens::issue);
		if (issued.isEmpty()) {
			KodiciaMetrics.loginFailure(kind.name().toLowerCase(Locale.ROOT));
		}
		return issued;
	}
}
