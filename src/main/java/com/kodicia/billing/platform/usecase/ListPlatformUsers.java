package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.dto.PlatformUserFilter;
import com.kodicia.billing.platform.service.PlatformUserService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListPlatformUsers {

	private final PlatformUserService service;

	public ListPlatformUsers(PlatformUserService service) {
		this.service = service;
	}

	public Page<PlatformUser> execute(PlatformUserFilter filter, Pageable pageable) {
		return service.search(filter, pageable);
	}
}
