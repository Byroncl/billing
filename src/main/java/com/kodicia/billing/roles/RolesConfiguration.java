package com.kodicia.billing.roles;

import com.kodicia.billing.roles.domain.PermissionCatalog;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The catalog of the code as an injectable bean, so a test context or a later feature can supply another one. */
@Configuration(proxyBeanMethods = false)
class RolesConfiguration {

	@Bean
	PermissionCatalog permissionCatalog() {
		return PermissionCatalog.defaults();
	}
}
