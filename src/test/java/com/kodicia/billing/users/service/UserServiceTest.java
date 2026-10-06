package com.kodicia.billing.users.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.tenants.service.TenantService;
import com.kodicia.billing.users.domain.DuplicateUserEmailException;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.domain.UserNotFoundException;
import com.kodicia.billing.users.repository.UserRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

	@Mock
	UserRepository repository;
	@Mock
	TenantService tenantService;

	PasswordEncoder encoder = new BCryptPasswordEncoder();

	private UserService service() {
		return new UserService(repository, tenantService, encoder);
	}

	@Test
	void hashPasswordProducesBcryptHashThatMatches() {
		String hash = service().hashPassword("secret-pass");

		assertThat(hash).startsWith("$2").isNotEqualTo("secret-pass").doesNotContain("secret-pass");
		assertThat(encoder.matches("secret-pass", hash)).isTrue();
		assertThat(encoder.matches("other-pass", hash)).isFalse();
	}

	@Test
	void resolveTenantIdUsesTenantsLookup() {
		UUID tenant = UUID.randomUUID();
		when(tenantService.internalIdOf(tenant)).thenReturn(42L);

		assertThat(service().resolveTenantId(tenant)).isEqualTo(42L);
	}

	@Test
	void findOrThrowIsScopedToTenant() {
		UUID tenant = UUID.randomUUID();
		UUID id = UUID.randomUUID();
		User user = User.create(42L, "a@b.com", "H", "A", "B", null, null);
		when(tenantService.internalIdOf(tenant)).thenReturn(42L);
		when(repository.findByPublicIdAndTenantId(id, 42L)).thenReturn(Optional.of(user));
		when(repository.findByPublicIdAndTenantId(user.getPublicId(), 99L)).thenReturn(Optional.empty());

		assertThat(service().findOrThrow(tenant, id)).isSameAs(user);

		UUID other = UUID.randomUUID();
		when(tenantService.internalIdOf(other)).thenReturn(99L);
		assertThatThrownBy(() -> service().findOrThrow(other, user.getPublicId()))
				.isInstanceOf(UserNotFoundException.class);
	}

	@Test
	void unknownTenantPropagatesNotFound() {
		UUID tenant = UUID.randomUUID();
		when(tenantService.internalIdOf(tenant)).thenThrow(new TenantNotFoundException(tenant));

		assertThatThrownBy(() -> service().findOrThrow(tenant, UUID.randomUUID()))
				.isInstanceOf(TenantNotFoundException.class);
	}

	@Test
	void emailAvailabilityIsGlobal() {
		when(repository.existsByEmail("taken@b.com")).thenReturn(true);
		UUID self = UUID.randomUUID();
		when(repository.existsByEmailAndPublicIdNot("taken@b.com", self)).thenReturn(true);

		assertThatThrownBy(() -> service().assertEmailAvailable("taken@b.com"))
				.isInstanceOf(DuplicateUserEmailException.class);
		assertThatThrownBy(() -> service().assertEmailAvailableExcluding("taken@b.com", self))
				.isInstanceOf(DuplicateUserEmailException.class);
		service().assertEmailAvailable("free@b.com");
		service().assertEmailAvailableExcluding("free@b.com", self);
	}
}
