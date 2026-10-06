package com.kodicia.billing.tenants.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.tenants.domain.DuplicateEmailException;
import com.kodicia.billing.tenants.domain.DuplicateSlugException;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import com.kodicia.billing.tenants.dto.TenantFilter;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TenantUseCasesTest {

	@Mock
	TenantService tenantService;

	@Test
	void createTenantChecksSlugAndPersistsActiveTenant() {
		when(tenantService.save(any(Tenant.class))).thenAnswer(inv -> inv.getArgument(0));

		Tenant created = new CreateTenant(tenantService).execute("Acme", "acme", "About", "http://p/a.png",
				"acme@example.com");

		verify(tenantService).assertSlugAvailable("acme");
		verify(tenantService).assertEmailAvailable("acme@example.com");
		assertThat(created.getPublicId()).isNotNull();
		assertThat(created.getDescription()).isEqualTo("About");
		assertThat(created.getProfilePhotoUrl()).isEqualTo("http://p/a.png");
		assertThat(created.getEmail()).isEqualTo("acme@example.com");
		assertThat(created.isBlocked()).isFalse();
		assertThat(created.getName()).isEqualTo("Acme");
		assertThat(created.getSlug()).isEqualTo("acme");
		assertThat(created.isActive()).isTrue();
		assertThat(created.getCreatedAt()).isNotNull();
	}

	@Test
	void createTenantFailsWhenSlugTaken() {
		org.mockito.Mockito.doThrow(new DuplicateSlugException("acme")).when(tenantService).assertSlugAvailable("acme");

		assertThatThrownBy(() -> new CreateTenant(tenantService).execute("Acme", "acme", null, null, "acme@example.com"))
				.isInstanceOf(DuplicateSlugException.class);
		verify(tenantService, never()).save(any());
	}

	@Test
	void createTenantFailsWhenEmailTaken() {
		org.mockito.Mockito.doThrow(new DuplicateEmailException("acme@example.com")).when(tenantService)
				.assertEmailAvailable("acme@example.com");

		assertThatThrownBy(() -> new CreateTenant(tenantService).execute("Acme", "acme", null, null, "acme@example.com"))
				.isInstanceOf(DuplicateEmailException.class);
		verify(tenantService, never()).save(any());
	}

	@Test
	void getTenantReturnsTenant() {
		Tenant tenant = Tenant.create("Acme", "acme", null, null, "acme@example.com");
		when(tenantService.findOrThrow(tenant.getPublicId())).thenReturn(tenant);

		assertThat(new GetTenant(tenantService).execute(tenant.getPublicId())).isSameAs(tenant);
	}

	@Test
	void getTenantPropagatesNotFound() {
		UUID id = UUID.randomUUID();
		when(tenantService.findOrThrow(id)).thenThrow(new TenantNotFoundException(id));

		assertThatThrownBy(() -> new GetTenant(tenantService).execute(id))
				.isInstanceOf(TenantNotFoundException.class);
	}

	@Test
	void listTenantsReturnsAll() {
		Page<Tenant> all = new PageImpl<>(List.of(Tenant.create("A", "a", null, null, "a@example.com"),
				Tenant.create("B", "b", null, null, "b@example.com")));
		TenantFilter filter = new TenantFilter(true, null, "a", null, null, null, null);
		Pageable pageable = PageRequest.of(0, 20);
		when(tenantService.search(filter, pageable)).thenReturn(all);

		assertThat(new ListTenants(tenantService).execute(filter, pageable)).isSameAs(all);
	}

	@Test
	void updateTenantAppliesAllProvidedFields() {
		Tenant tenant = Tenant.create("Old", "acme", "desc", "http://p/1.png", "old@example.com");
		when(tenantService.findOrThrow(tenant.getPublicId())).thenReturn(tenant);
		when(tenantService.save(tenant)).thenReturn(tenant);

		Tenant updated = new UpdateTenant(tenantService).execute(tenant.getPublicId(), "New", "new desc",
				"http://p/2.png", "new@example.com");

		verify(tenantService).assertEmailAvailableExcluding("new@example.com", tenant.getPublicId());
		assertThat(updated.getName()).isEqualTo("New");
		assertThat(updated.getDescription()).isEqualTo("new desc");
		assertThat(updated.getProfilePhotoUrl()).isEqualTo("http://p/2.png");
		assertThat(updated.getEmail()).isEqualTo("new@example.com");
		assertThat(updated.getSlug()).isEqualTo("acme");
		verify(tenantService).save(tenant);
	}

	@Test
	void updateTenantIsPartialAndSkipsEmailCheckWhenEmailAbsent() {
		Tenant tenant = Tenant.create("Old", "acme", "desc", "http://p/1.png", "old@example.com");
		when(tenantService.findOrThrow(tenant.getPublicId())).thenReturn(tenant);
		when(tenantService.save(tenant)).thenReturn(tenant);

		Tenant updated = new UpdateTenant(tenantService).execute(tenant.getPublicId(), "New", null, null, null);

		assertThat(updated.getName()).isEqualTo("New");
		assertThat(updated.getDescription()).isEqualTo("desc");
		assertThat(updated.getProfilePhotoUrl()).isEqualTo("http://p/1.png");
		assertThat(updated.getEmail()).isEqualTo("old@example.com");
		verify(tenantService, never()).assertEmailAvailableExcluding(any(), any());
	}

	@Test
	void updateTenantFailsWhenEmailTakenByAnotherTenant() {
		Tenant tenant = Tenant.create("Old", "acme", null, null, "old@example.com");
		when(tenantService.findOrThrow(tenant.getPublicId())).thenReturn(tenant);
		org.mockito.Mockito.doThrow(new DuplicateEmailException("taken@example.com")).when(tenantService)
				.assertEmailAvailableExcluding("taken@example.com", tenant.getPublicId());

		assertThatThrownBy(() -> new UpdateTenant(tenantService).execute(tenant.getPublicId(), null, null, null,
				"taken@example.com")).isInstanceOf(DuplicateEmailException.class);
		verify(tenantService, never()).save(any());
		assertThat(tenant.getEmail()).isEqualTo("old@example.com");
	}

	private Tenant stubbed() {
		Tenant tenant = Tenant.create("Acme", "acme", null, null, "acme@example.com");
		when(tenantService.findOrThrow(tenant.getPublicId())).thenReturn(tenant);
		org.mockito.Mockito.lenient().when(tenantService.save(tenant)).thenReturn(tenant);
		return tenant;
	}

	@Test
	void deactivateTenantDisablesAndSaves() {
		Tenant tenant = stubbed();

		Tenant result = new DeactivateTenant(tenantService).execute(tenant.getPublicId());

		assertThat(result.isActive()).isFalse();
		assertThat(result.isBlocked()).isFalse();
		verify(tenantService).save(tenant);
	}

	@Test
	void deactivateIsIdempotentAndDoesNotSaveOrTouchOnNoOp() {
		Tenant tenant = stubbed();
		tenant.deactivate();
		java.time.Instant before = tenant.getUpdatedAt();

		Tenant result = new DeactivateTenant(tenantService).execute(tenant.getPublicId());

		assertThat(result.isActive()).isFalse();
		assertThat(result.getUpdatedAt()).isEqualTo(before);
		verify(tenantService, never()).save(any());
	}

	@Test
	void activateTenantEnablesAndSaves() {
		Tenant tenant = stubbed();
		tenant.deactivate();

		assertThat(new ActivateTenant(tenantService).execute(tenant.getPublicId()).isActive()).isTrue();
		verify(tenantService).save(tenant);
	}

	@Test
	void activateIsIdempotentOnActiveTenant() {
		Tenant tenant = stubbed();
		java.time.Instant before = tenant.getUpdatedAt();

		Tenant result = new ActivateTenant(tenantService).execute(tenant.getPublicId());

		assertThat(result.isActive()).isTrue();
		assertThat(result.getUpdatedAt()).isEqualTo(before);
		verify(tenantService, never()).save(any());
	}

	@Test
	void blockTenantBlocksWithoutChangingActive() {
		Tenant tenant = stubbed();

		Tenant result = new BlockTenant(tenantService).execute(tenant.getPublicId());

		assertThat(result.isBlocked()).isTrue();
		assertThat(result.isActive()).isTrue();
		verify(tenantService).save(tenant);
	}

	@Test
	void blockIsIdempotent() {
		Tenant tenant = stubbed();
		tenant.block();

		assertThat(new BlockTenant(tenantService).execute(tenant.getPublicId()).isBlocked()).isTrue();
		verify(tenantService, never()).save(any());
	}

	@Test
	void unblockTenantUnblocksAndIsIdempotent() {
		Tenant tenant = stubbed();
		tenant.block();

		assertThat(new UnblockTenant(tenantService).execute(tenant.getPublicId()).isBlocked()).isFalse();
		verify(tenantService).save(tenant);
		org.mockito.Mockito.clearInvocations(tenantService);

		assertThat(new UnblockTenant(tenantService).execute(tenant.getPublicId()).isBlocked()).isFalse();
		verify(tenantService, never()).save(any());
	}

	@Test
	void stateUseCasesPropagateNotFound() {
		UUID id = UUID.randomUUID();
		when(tenantService.findOrThrow(id)).thenThrow(new TenantNotFoundException(id));

		assertThatThrownBy(() -> new BlockTenant(tenantService).execute(id)).isInstanceOf(TenantNotFoundException.class);
		assertThatThrownBy(() -> new UnblockTenant(tenantService).execute(id)).isInstanceOf(TenantNotFoundException.class);
		assertThatThrownBy(() -> new ActivateTenant(tenantService).execute(id)).isInstanceOf(TenantNotFoundException.class);
		assertThatThrownBy(() -> new DeactivateTenant(tenantService).execute(id)).isInstanceOf(TenantNotFoundException.class);
		verify(tenantService, never()).save(any());
	}
}
