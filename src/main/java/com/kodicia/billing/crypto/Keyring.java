package com.kodicia.billing.crypto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;

/**
 * The immutable set of AES-256 keys the application can decrypt with, and which one is ACTIVE for new writes. Built
 * (and validated) by {@link KeyringFactory}. Key material is reachable only inside this package (the codec); the id list
 * is not secret and is what the operator status shows. This is also the seam where a KMS or Vault lookup would plug in.
 */
public final class Keyring {

	private final Map<String, SecretKeySpec> keys;
	private final List<String> ids;
	private final String activeId;

	Keyring(Map<String, SecretKeySpec> keys, String activeId) {
		this.keys = Collections.unmodifiableMap(new LinkedHashMap<>(keys));
		this.ids = Collections.unmodifiableList(new ArrayList<>(keys.keySet()));
		this.activeId = activeId;
	}

	/** The id new writes are encrypted under. */
	public String activeId() {
		return activeId;
	}

	/** All configured key ids in configuration order (k0 first when present). */
	public List<String> ids() {
		return ids;
	}

	public boolean contains(String id) {
		return keys.containsKey(id);
	}

	/** Package-private on purpose: only the codec touches key material. */
	SecretKeySpec key(String id) {
		return keys.get(id);
	}

	@Override
	public String toString() {
		return "Keyring[ids=" + ids + ", active=" + activeId + "]";
	}
}
