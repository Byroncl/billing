package com.kodicia.billing.platform.service;

import com.kodicia.billing.platform.domain.DuplicatePlatformUserEmailException;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.domain.PlatformUserNotFoundException;
import com.kodicia.billing.platform.dto.PlatformUserFilter;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.platform.repository.PlatformUserSpecifications;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Shared platform user domain logic reused by the use cases. */
@Service
public class PlatformUserService {

	private final PlatformUserRepository repository;
	private final PasswordEncoder passwordEncoder;

	public PlatformUserService(PlatformUserRepository repository, PasswordEncoder passwordEncoder) {
		this.repository = repository;
		this.passwordEncoder = passwordEncoder;
	}

	/** Emails are compared and stored trimmed and lowercase, so login is case-insensitive. */
	public static String normalizeEmail(String email) {
		return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
	}

	public PlatformUser findOrThrow(UUID publicId) {
		return repository.findByPublicId(publicId).orElseThrow(() -> new PlatformUserNotFoundException(publicId));
	}

	/** The user under a row lock, for the operations that can reduce the active SUPER_ADMIN holders; needs a transaction. */
	public PlatformUser findForUpdateOrThrow(UUID publicId) {
		return repository.findByPublicIdForUpdate(publicId).orElseThrow(() -> new PlatformUserNotFoundException(publicId));
	}

	public Page<PlatformUser> search(PlatformUserFilter filter, Pageable pageable) {
		return repository.findAll(PlatformUserSpecifications.from(filter), pageable);
	}

	public void assertEmailAvailable(String normalizedEmail) {
		if (repository.existsByEmail(normalizedEmail)) {
			throw new DuplicatePlatformUserEmailException(normalizedEmail);
		}
	}

	/** BCrypt hash of the raw password. */
	public String hashPassword(String rawPassword) {
		return passwordEncoder.encode(rawPassword);
	}

	public PlatformUser save(PlatformUser user) {
		return repository.save(user);
	}
}
