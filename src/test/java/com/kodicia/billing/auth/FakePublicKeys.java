package com.kodicia.billing.auth;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** In-memory {@link PublicKeyLookup} for filter tests: exact-match map plus a record of every lookup. */
public class FakePublicKeys implements PublicKeyLookup {

	public final Map<String, PublicKeyAccess> byKey = new HashMap<>();
	public final List<String> lookups = new ArrayList<>();

	@Override
	public Optional<PublicKeyAccess> findByPublicKey(String publicKey) {
		lookups.add(publicKey);
		return Optional.ofNullable(byKey.get(publicKey));
	}

	/** Registers an active, unexpired key of a usable tenant. */
	public PublicKeyAccess register(String publicKey, Long apiKeyId, Long tenantId) {
		PublicKeyAccess access = new PublicKeyAccess(apiKeyId, tenantId, true, null, true);
		byKey.put(publicKey, access);
		return access;
	}

	public void clear() {
		byKey.clear();
		lookups.clear();
	}
}
