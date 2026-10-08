package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import com.kodicia.billing.roles.service.LastSuperAdminGuard;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DeactivatePlatformUser {

	private final PlatformUserService service;
	private final LastSuperAdminGuard lastSuperAdmin;

	public DeactivatePlatformUser(PlatformUserService service, LastSuperAdminGuard lastSuperAdmin) {
		this.service = service;
		this.lastSuperAdmin = lastSuperAdmin;
	}

	/**
	 * Idempotent. Deactivating the last ACTIVE holder of SUPER_ADMIN is refused (409), by anyone including the user itself; a
	 * user may deactivate itself while another active SUPER_ADMIN exists (T40b2 replaced the old "never itself" rule). The
	 * user row is locked first, then the guard decides (and takes the SUPER_ADMIN lock only for a holder), all in this
	 * transaction.
	 */
	@Transactional
	public PlatformUser execute(UUID publicId) {
		PlatformUser user = service.findForUpdateOrThrow(publicId);
		if (user.isActive()) {
			lastSuperAdmin.protect(user.getId());
		}
		if (user.deactivate()) {
			service.save(user);
		}
		return user;
	}
}
