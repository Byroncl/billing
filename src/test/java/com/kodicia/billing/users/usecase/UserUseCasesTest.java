package com.kodicia.billing.users.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.users.domain.DuplicateUserEmailException;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.domain.UserNotFoundException;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.service.UserService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class UserUseCasesTest {

	static final UUID TENANT = UUID.randomUUID();

	@Mock
	UserService userService;
	@Mock
	com.kodicia.billing.roles.service.UserRoleAdminService roles;
	@Mock
	com.kodicia.billing.roles.service.LastTenantOwnerGuard lastOwner;

	private static User ana() {
		return User.create(7L, "ana@example.com", "HASH", "Ana", "Lopez", "555", "http://p/a.png");
	}

	@Test
	void createHashesPasswordAndPersistsActiveUserInResolvedTenant() {
		when(userService.resolveTenantId(TENANT)).thenReturn(7L);
		when(userService.hashPassword("secret-pass")).thenReturn("HASH");
		when(userService.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

		User created = new CreateUser(userService, roles).execute(TENANT, "ana@example.com", "secret-pass", "Ana", "Lopez",
				"555", "http://p/a.png", null);

		verify(userService).assertEmailAvailable("ana@example.com");
		// T40b2: the default roles are resolved before the user is saved and assigned in the same use case
		verify(roles).resolveForNewTenantUser(7L, null);
		verify(roles).assignToNewTenantUser(any(), any());
		assertThat(created.getTenantId()).isEqualTo(7L);
		assertThat(created.getPasswordHash()).isEqualTo("HASH").isNotEqualTo("secret-pass");
		assertThat(created.getPublicId()).isNotNull();
		assertThat(created.getEmail()).isEqualTo("ana@example.com");
		assertThat(created.getFirstName()).isEqualTo("Ana");
		assertThat(created.getLastName()).isEqualTo("Lopez");
		assertThat(created.getPhone()).isEqualTo("555");
		assertThat(created.getProfilePhotoUrl()).isEqualTo("http://p/a.png");
		assertThat(created.isActive()).isTrue();
		assertThat(created.isBlocked()).isFalse();
		assertThat(created.getEmailVerifiedAt()).isNull();
		assertThat(created.getLastLoginAt()).isNull();
		assertThat(created.getCreatedAt()).isNotNull();
	}

	@Test
	void createFailsWhenTenantUnknown() {
		when(userService.resolveTenantId(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		assertThatThrownBy(() -> new CreateUser(userService, roles).execute(TENANT, "a@b.com", "secret-pass", "A", "B", null,
				null, null)).isInstanceOf(TenantNotFoundException.class);
		verify(userService, never()).save(any());
	}

	@Test
	void createFailsWhenEmailTaken() {
		when(userService.resolveTenantId(TENANT)).thenReturn(7L);
		doThrow(new DuplicateUserEmailException("a@b.com")).when(userService).assertEmailAvailable("a@b.com");

		assertThatThrownBy(() -> new CreateUser(userService, roles).execute(TENANT, "a@b.com", "secret-pass", "A", "B", null,
				null, null)).isInstanceOf(DuplicateUserEmailException.class);
		verify(userService, never()).save(any());
		verify(userService, never()).hashPassword(any());
	}

	@Test
	void getReturnsUserOrPropagatesNotFound() {
		User user = ana();
		when(userService.findOrThrow(TENANT, user.getPublicId())).thenReturn(user);
		assertThat(new GetUser(userService).execute(TENANT, user.getPublicId())).isSameAs(user);

		UUID missing = UUID.randomUUID();
		when(userService.findOrThrow(TENANT, missing)).thenThrow(new UserNotFoundException(missing));
		assertThatThrownBy(() -> new GetUser(userService).execute(TENANT, missing))
				.isInstanceOf(UserNotFoundException.class);
	}

	@Test
	void listDelegatesToServiceWithFilterAndPageable() {
		UserFilter filter = new UserFilter(true, null, "ana", null, null, null);
		Pageable pageable = PageRequest.of(0, 20);
		Page<User> page = new PageImpl<>(List.of(ana()), pageable, 1);
		when(userService.search(TENANT, filter, pageable)).thenReturn(page);

		assertThat(new ListUsers(userService).execute(TENANT, filter, pageable)).isSameAs(page);
	}

	@Test
	void updateAppliesOnlyNonNullFieldsAndChecksEmailExcludingItself() {
		User user = ana();
		when(userService.findOrThrow(TENANT, user.getPublicId())).thenReturn(user);
		when(userService.save(user)).thenReturn(user);

		new UpdateUser(userService).execute(TENANT, user.getPublicId(), "Anna", null, null, null, "new@example.com");

		verify(userService).assertEmailAvailableExcluding("new@example.com", user.getPublicId());
		assertThat(user.getFirstName()).isEqualTo("Anna");
		assertThat(user.getLastName()).isEqualTo("Lopez");
		assertThat(user.getEmail()).isEqualTo("new@example.com");
		assertThat(user.getPasswordHash()).isEqualTo("HASH");
	}

	@Test
	void updateWithoutEmailSkipsUniquenessCheck() {
		User user = ana();
		when(userService.findOrThrow(TENANT, user.getPublicId())).thenReturn(user);
		when(userService.save(user)).thenReturn(user);

		new UpdateUser(userService).execute(TENANT, user.getPublicId(), null, "Perez", null, null, null);

		verify(userService, never()).assertEmailAvailableExcluding(any(), any());
		assertThat(user.getLastName()).isEqualTo("Perez");
	}

	@Test
	void updateFailsOnDuplicateEmailWithoutSaving() {
		User user = ana();
		when(userService.findOrThrow(TENANT, user.getPublicId())).thenReturn(user);
		doThrow(new DuplicateUserEmailException("x@y.com")).when(userService)
				.assertEmailAvailableExcluding("x@y.com", user.getPublicId());

		assertThatThrownBy(() -> new UpdateUser(userService).execute(TENANT, user.getPublicId(), null, null, null,
				null, "x@y.com")).isInstanceOf(DuplicateUserEmailException.class);
		verify(userService, never()).save(any());
	}

	@Test
	void deactivateAndActivateAreIdempotent() {
		User user = ana();
		when(userService.findForUpdateOrThrow(TENANT, user.getPublicId())).thenReturn(user);
		when(userService.findOrThrow(TENANT, user.getPublicId())).thenReturn(user);

		new DeactivateUser(userService, lastOwner).execute(TENANT, user.getPublicId());
		assertThat(user.isActive()).isFalse();
		verify(userService).save(user);

		new DeactivateUser(userService, lastOwner).execute(TENANT, user.getPublicId());
		verify(userService, org.mockito.Mockito.times(1)).save(user);

		new ActivateUser(userService).execute(TENANT, user.getPublicId());
		assertThat(user.isActive()).isTrue();
		verify(userService, org.mockito.Mockito.times(2)).save(user);

		new ActivateUser(userService).execute(TENANT, user.getPublicId());
		verify(userService, org.mockito.Mockito.times(2)).save(user);
	}

	@Test
	void blockAndUnblockAreIdempotentAndIndependentFromActive() {
		User user = ana();
		when(userService.findForUpdateOrThrow(TENANT, user.getPublicId())).thenReturn(user);
		when(userService.findOrThrow(TENANT, user.getPublicId())).thenReturn(user);

		new BlockUser(userService, lastOwner).execute(TENANT, user.getPublicId());
		assertThat(user.isBlocked()).isTrue();
		assertThat(user.isActive()).isTrue();
		verify(userService, org.mockito.Mockito.times(1)).save(user);

		new BlockUser(userService, lastOwner).execute(TENANT, user.getPublicId());
		verify(userService, org.mockito.Mockito.times(1)).save(user);

		new UnblockUser(userService).execute(TENANT, user.getPublicId());
		assertThat(user.isBlocked()).isFalse();
		verify(userService, org.mockito.Mockito.times(2)).save(user);

		new UnblockUser(userService).execute(TENANT, user.getPublicId());
		verify(userService, org.mockito.Mockito.times(2)).save(user);
	}

	@Test
	void stateChangeOnUserOfAnotherTenantPropagatesNotFound() {
		UUID id = UUID.randomUUID();
		when(userService.findForUpdateOrThrow(TENANT, id)).thenThrow(new UserNotFoundException(id));

		assertThatThrownBy(() -> new BlockUser(userService, lastOwner).execute(TENANT, id))
				.isInstanceOf(UserNotFoundException.class);
		verify(userService, never()).save(any());
	}
}
