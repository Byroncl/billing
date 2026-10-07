package com.kodicia.billing.platform;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.dto.PlatformPasswordPolicy;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Solves the chicken and egg of the admin API: at startup, when {@code platform_users} is EMPTY and both
 * {@code PLATFORM_ADMIN_EMAIL} and {@code PLATFORM_ADMIN_PASSWORD} are set, creates the first platform user from them.
 * It never creates a user when the table already has one (so a changed environment can never add a back door), and
 * the password is hashed immediately and never logged. With the table empty and the variables missing it starts
 * normally and logs one warning that names the variables but contains no value.
 */
@Component
public class PlatformAdminBootstrap implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(PlatformAdminBootstrap.class);
	private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+");

	private final PlatformUserRepository repository;
	private final PasswordEncoder encoder;
	private final String email;
	private final String password;

	public PlatformAdminBootstrap(PlatformUserRepository repository, PasswordEncoder encoder,
			@Value("${kodicia.platform.admin.email:}") String email,
			@Value("${kodicia.platform.admin.password:}") String password) {
		this.repository = repository;
		this.encoder = encoder;
		this.email = email;
		this.password = password;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (repository.count() > 0) {
			return;
		}
		if (isBlank(email) || isBlank(password)) {
			log.warn("No platform user exists and PLATFORM_ADMIN_EMAIL / PLATFORM_ADMIN_PASSWORD are not both set: "
					+ "the admin API cannot be used until a first platform admin is created.");
			return;
		}
		String normalized = PlatformUserService.normalizeEmail(email);
		if (normalized.length() > 255 || !EMAIL.matcher(normalized).matches()) {
			throw new IllegalStateException("PLATFORM_ADMIN_EMAIL is not a valid email address");
		}
		if (!PlatformPasswordPolicy.isAcceptable(password)) {
			throw new IllegalStateException("PLATFORM_ADMIN_PASSWORD must have at least "
					+ PlatformPasswordPolicy.MIN_LENGTH + " characters and at most " + PlatformPasswordPolicy.MAX_BYTES
					+ " bytes");
		}
		try {
			repository.saveAndFlush(PlatformUser.create(normalized, encoder.encode(password), "Platform", "Admin"));
			log.info("Created the first platform admin from PLATFORM_ADMIN_EMAIL.");
		} catch (DataIntegrityViolationException e) {
			// Another instance created it first: the table is no longer empty, which is all that matters.
			log.info("The first platform admin was created concurrently; nothing to do.");
		}
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	/** Never includes the configured password. */
	@Override
	public String toString() {
		return "PlatformAdminBootstrap";
	}
}
