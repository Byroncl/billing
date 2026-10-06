package com.kodicia.billing.tenants.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class TenantServiceLookupTest {

	@Mock
	TenantRepository repository;

	@Test
	void internalIdOfResolvesPublicIdToInternalId() {
		Tenant tenant = Tenant.create("Acme", "acme", null, null, "acme@example.com");
		ReflectionTestUtils.setField(tenant, "id", 5L);
		when(repository.findByPublicId(tenant.getPublicId())).thenReturn(Optional.of(tenant));

		assertThat(new TenantService(repository).internalIdOf(tenant.getPublicId())).isEqualTo(5L);
	}

	@Test
	void internalIdOfThrowsNotFoundForUnknownTenant() {
		UUID id = UUID.randomUUID();
		when(repository.findByPublicId(id)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> new TenantService(repository).internalIdOf(id))
				.isInstanceOf(TenantNotFoundException.class);
	}
}
