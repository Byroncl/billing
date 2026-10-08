package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import com.kodicia.billing.roles.service.LastSuperAdminGuard;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class BlockPlatformUser {

	private final PlatformUserService service;
	private final LastSuperAdminGuard lastSuperAdmin;

	public BlockPlatformUser(PlatformUserService service, LastSuperAdminGuard lastSuperAdmin) {
		this.service = service;
		this.lastSuperAdmin = lastSuperAdmin;
	}

	/**
	 * Idempotent. Blocking the last ACTIVE holder of SUPER_ADMIN is refused (409), by anyone including the user itself; a user
	 * may block itself while another active SUPER_ADMIN exists (T40b2 replaced the old "never itself" rule).
	 */
	@Transactional
	public PlatformUser execute(UUID publicId) {
		PlatformUser user = service.findForUpdateOrThrow(publicId);
		if (!user.isBlocked()) {
			lastSuperAdmin.protect(user.getId());
		}
		if (user.block()) {
			service.save(user);
		}
		return user;
	}
}
