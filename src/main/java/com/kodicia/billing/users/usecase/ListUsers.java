package com.kodicia.billing.users.usecase;

import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.service.UserService;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListUsers {

	private final UserService userService;

	public ListUsers(UserService userService) {
		this.userService = userService;
	}

	public Page<User> execute(UUID tenantPublicId, UserFilter filter, Pageable pageable) {
		return userService.search(tenantPublicId, filter, pageable);
	}
}
