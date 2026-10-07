package com.kodicia.billing.login;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * The single BCrypt verification of every login attempt. When there is no stored hash (unknown email) it verifies
 * against a dummy hash of the same cost, so an unknown email takes about as long as a wrong password and the
 * response time does not reveal which emails exist. A password over BCrypt's 72-byte limit can never be a valid
 * password (creation refuses them), so it is a failure too instead of a silently truncated match.
 */
@Component
public class CredentialVerifier {

	static final int MAX_PASSWORD_BYTES = 72;

	private final PasswordEncoder encoder;
	/** Hash of a random value nobody knows, produced by the application's own encoder (same cost as real hashes). */
	private final String dummyHash;

	public CredentialVerifier(PasswordEncoder encoder) {
		this.encoder = encoder;
		this.dummyHash = encoder.encode(UUID.randomUUID().toString());
	}

	/** @param storedHash the user's hash, or null when the email is unknown */
	public boolean verify(String rawPassword, String storedHash) {
		boolean known = storedHash != null;
		String hash = known ? storedHash : dummyHash;
		String candidate = rawPassword == null ? "" : rawPassword;
		boolean withinLimit = candidate.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES;
		// One verification in every case, so the work done never depends on the outcome.
		boolean matches = encoder.matches(withinLimit ? candidate : "", hash);
		return known && withinLimit && matches;
	}

	@Override
	public String toString() {
		return "CredentialVerifier";
	}
}
