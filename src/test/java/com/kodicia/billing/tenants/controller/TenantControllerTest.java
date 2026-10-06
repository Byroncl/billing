package com.kodicia.billing.tenants.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.shared.GlobalExceptionHandler;
import com.kodicia.billing.tenants.domain.DuplicateEmailException;
import com.kodicia.billing.tenants.domain.DuplicateSlugException;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.tenants.dto.TenantFilter;
import com.kodicia.billing.tenants.usecase.ActivateTenant;
import com.kodicia.billing.tenants.usecase.CreateTenant;
import com.kodicia.billing.tenants.usecase.BlockTenant;
import com.kodicia.billing.tenants.usecase.DeactivateTenant;
import com.kodicia.billing.tenants.usecase.UnblockTenant;
import com.kodicia.billing.tenants.usecase.GetTenant;
import com.kodicia.billing.tenants.usecase.ListTenants;
import com.kodicia.billing.tenants.usecase.UpdateTenant;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TenantController.class)
@Import(GlobalExceptionHandler.class)
class TenantControllerTest {

	@Autowired
	MockMvc mvc;

	@MockitoBean
	CreateTenant createTenant;
	@MockitoBean
	GetTenant getTenant;
	@MockitoBean
	ListTenants listTenants;
	@MockitoBean
	UpdateTenant updateTenant;
	@MockitoBean
	DeactivateTenant deactivateTenant;
	@MockitoBean
	BlockTenant blockTenant;
	@MockitoBean
	UnblockTenant unblockTenant;
	@MockitoBean
	ActivateTenant activateTenant;

	private static Tenant acme() {
		Tenant tenant = Tenant.create("Acme", "acme", "About", "http://p/a.png", "acme@example.com");
		ReflectionTestUtils.setField(tenant, "version", 3L);
		return tenant;
	}

	private static final String CREATE_BODY = "{\"name\":\"Acme\",\"slug\":\"acme\",\"description\":\"About\","
			+ "\"profilePhotoUrl\":\"http://p/a.png\",\"email\":\"acme@example.com\"}";

	@Test
	void createReturns201WithBody() throws Exception {
		Tenant tenant = acme();
		when(createTenant.execute("Acme", "acme", "About", "http://p/a.png", "acme@example.com")).thenReturn(tenant);

		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.publicId").value(tenant.getPublicId().toString()))
				.andExpect(jsonPath("$.slug").value("acme"))
				.andExpect(jsonPath("$.description").value("About"))
				.andExpect(jsonPath("$.profilePhotoUrl").value("http://p/a.png"))
				.andExpect(jsonPath("$.email").value("acme@example.com"))
				.andExpect(jsonPath("$.active").value(true))
				.andExpect(jsonPath("$.blocked").value(false))
				.andExpect(jsonPath("$.version").value(3));
	}

	@Test
	void responseExposesOnlyPublicIdNotNumericId() throws Exception {
		Tenant tenant = acme();
		ReflectionTestUtils.setField(tenant, "id", 42L);
		when(getTenant.execute(tenant.getPublicId())).thenReturn(tenant);

		mvc.perform(get("/api/v1/tenants/{publicId}", tenant.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(tenant.getPublicId().toString()))
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("\"id\""))));
	}

	@Test
	void createWithOptionalFieldsOmittedReturns201() throws Exception {
		Tenant tenant = Tenant.create("Acme", "acme", null, null, "acme@example.com");
		when(createTenant.execute("Acme", "acme", null, null, "acme@example.com")).thenReturn(tenant);

		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Acme\",\"slug\":\"acme\",\"email\":\"acme@example.com\"}"))
				.andExpect(status().isCreated());
	}

	@Test
	void createWithInvalidEmailOrMissingEmailReturns400() throws Exception {
		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Acme\",\"slug\":\"acme\",\"email\":\"nope\"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Acme\",\"slug\":\"acme\"}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void createWithDuplicateEmailReturns409ProblemDetail() throws Exception {
		when(createTenant.execute(any(), any(), any(), any(), any()))
				.thenThrow(new DuplicateEmailException("acme@example.com"));

		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.detail").exists());
	}

	@Test
	void createWithInvalidBodyReturns400ProblemDetail() throws Exception {
		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"\",\"slug\":\"Bad Slug!\",\"email\":\"a@b.co\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.title").exists());
	}

	@Test
	void createWithDuplicateSlugReturns409ProblemDetail() throws Exception {
		when(createTenant.execute(any(), any(), any(), any(), any())).thenThrow(new DuplicateSlugException("acme"));

		mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.detail").exists());
	}

	@Test
	void getReturnsTenant() throws Exception {
		Tenant tenant = acme();
		when(getTenant.execute(tenant.getPublicId())).thenReturn(tenant);

		mvc.perform(get("/api/v1/tenants/{id}", tenant.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("Acme"));
	}

	@Test
	void getUnknownReturns404ProblemDetail() throws Exception {
		UUID id = UUID.randomUUID();
		when(getTenant.execute(id)).thenThrow(new TenantNotFoundException(id));

		mvc.perform(get("/api/v1/tenants/{id}", id))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.status").value(404))
				.andExpect(jsonPath("$.detail").exists());
	}

	@Test
	void getWithMalformedIdReturns400() throws Exception {
		mvc.perform(get("/api/v1/tenants/not-a-uuid")).andExpect(status().isBadRequest());
	}

	private void stubEmptyList() {
		when(listTenants.execute(any(), any())).thenAnswer(inv -> new PageImpl<Tenant>(List.of(),
				inv.getArgument(1, Pageable.class), 0));
	}

	@Test
	void listReturnsStableEnvelope() throws Exception {
		Pageable pageable = PageRequest.of(0, 20);
		Page<Tenant> page = new PageImpl<>(List.of(Tenant.create("A", "a", null, null, "a@example.com"),
				Tenant.create("B", "b", null, null, "b@example.com")), pageable, 45);
		when(listTenants.execute(any(), any())).thenReturn(page);

		mvc.perform(get("/api/v1/tenants"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content.length()").value(2))
				.andExpect(jsonPath("$.content[0].slug").value("a"))
				.andExpect(jsonPath("$.content[0].active").value(true))
				.andExpect(jsonPath("$.content[0].blocked").value(false))
				.andExpect(jsonPath("$.page").value(0))
				.andExpect(jsonPath("$.size").value(20))
				.andExpect(jsonPath("$.totalElements").value(45))
				.andExpect(jsonPath("$.totalPages").value(3))
				.andExpect(jsonPath("$.pageable").doesNotExist());
	}

	@Test
	void listUsesDefaultsWhenNoParams() throws Exception {
		stubEmptyList();

		mvc.perform(get("/api/v1/tenants")).andExpect(status().isOk());

		ArgumentCaptor<TenantFilter> filter = ArgumentCaptor.forClass(TenantFilter.class);
		ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
		verify(listTenants).execute(filter.capture(), pageable.capture());
		assertThat(filter.getValue()).isEqualTo(new TenantFilter(null, null, null, null, null, null, null));
		assertThat(pageable.getValue().getPageNumber()).isZero();
		assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
		assertThat(pageable.getValue().getSort().getOrderFor("createdAt").getDirection())
				.isEqualTo(Sort.Direction.DESC);
	}

	@Test
	void listPassesFiltersPagingAndSort() throws Exception {
		stubEmptyList();

		mvc.perform(get("/api/v1/tenants").param("active", "true").param("blocked", "false").param("name", "Ac")
				.param("email", "@ex").param("slug", "ac").param("createdFrom", "2026-01-01T00:00:00Z")
				.param("createdTo", "2026-02-01T00:00:00Z").param("page", "2").param("size", "100")
				.param("sort", "name,asc")).andExpect(status().isOk());

		ArgumentCaptor<TenantFilter> filter = ArgumentCaptor.forClass(TenantFilter.class);
		ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
		verify(listTenants).execute(filter.capture(), pageable.capture());
		assertThat(filter.getValue()).isEqualTo(new TenantFilter(true, false, "Ac", "@ex", "ac",
				Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-02-01T00:00:00Z")));
		assertThat(pageable.getValue().getPageNumber()).isEqualTo(2);
		assertThat(pageable.getValue().getPageSize()).isEqualTo(100);
		assertThat(pageable.getValue().getSort().getOrderFor("name").getDirection()).isEqualTo(Sort.Direction.ASC);
	}

	@Test
	void listRejectsInvalidPagingAndSortWith400ProblemDetail() throws Exception {
		for (String[] bad : new String[][] { { "size", "101" }, { "size", "0" }, { "size", "-1" }, { "page", "-1" },
				{ "page", "abc" }, { "sort", "password,asc" }, { "sort", "name,sideways" }, { "sort", "name,asc,x" } }) {
			mvc.perform(get("/api/v1/tenants").param(bad[0], bad[1]))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.status").value(400));
		}
	}

	@Test
	void listRejectsInvalidBooleanOrDateWith400() throws Exception {
		mvc.perform(get("/api/v1/tenants").param("active", "maybe")).andExpect(status().isBadRequest());
		mvc.perform(get("/api/v1/tenants").param("blocked", "2")).andExpect(status().isBadRequest());
		mvc.perform(get("/api/v1/tenants").param("createdFrom", "yesterday")).andExpect(status().isBadRequest());
		mvc.perform(get("/api/v1/tenants").param("createdTo", "2026-13-45")).andExpect(status().isBadRequest());
	}

	@Test
	void patchAppliesPartialUpdate() throws Exception {
		Tenant tenant = acme();
		when(updateTenant.execute(eq(tenant.getPublicId()), eq("New"), isNull(), isNull(), eq("new@example.com")))
				.thenReturn(tenant);

		mvc.perform(patch("/api/v1/tenants/{publicId}", tenant.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"New\",\"email\":\"new@example.com\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(tenant.getPublicId().toString()));
	}

	@Test
	void patchWithBlankNameOrInvalidEmailReturns400() throws Exception {
		mvc.perform(patch("/api/v1/tenants/{publicId}", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\" \"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(patch("/api/v1/tenants/{publicId}", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"nope\"}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void patchWithDuplicateEmailReturns409() throws Exception {
		when(updateTenant.execute(any(), any(), any(), any(), any()))
				.thenThrow(new DuplicateEmailException("taken@example.com"));

		mvc.perform(patch("/api/v1/tenants/{publicId}", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"taken@example.com\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409));
	}

	@Test
	void deleteRouteDoesNotExist() throws Exception {
		mvc.perform(delete("/api/v1/tenants/{publicId}", UUID.randomUUID())).andExpect(status().isMethodNotAllowed());
	}

	@Test
	void activateAndDeactivateReturnTenant() throws Exception {
		Tenant tenant = acme();
		tenant.deactivate();
		when(deactivateTenant.execute(tenant.getPublicId())).thenReturn(tenant);
		when(activateTenant.execute(tenant.getPublicId())).thenAnswer(inv -> {
			tenant.activate();
			return tenant;
		});

		mvc.perform(post("/api/v1/tenants/{id}/deactivate", tenant.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false))
				.andExpect(jsonPath("$.blocked").value(false));
		mvc.perform(post("/api/v1/tenants/{id}/activate", tenant.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(true));
	}

	@Test
	void suspendRouteIsGone() throws Exception {
		mvc.perform(post("/api/v1/tenants/{id}/suspend", UUID.randomUUID())).andExpect(status().is4xxClientError());
	}

	@Test
	void blockAndUnblockReturnTenantWithBothFlags() throws Exception {
		Tenant tenant = acme();
		tenant.block();
		when(blockTenant.execute(tenant.getPublicId())).thenReturn(tenant);
		when(unblockTenant.execute(tenant.getPublicId())).thenAnswer(inv -> {
			tenant.unblock();
			return tenant;
		});

		mvc.perform(post("/api/v1/tenants/{id}/block", tenant.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.blocked").value(true))
				.andExpect(jsonPath("$.active").value(true));
		mvc.perform(post("/api/v1/tenants/{id}/unblock", tenant.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.blocked").value(false))
				.andExpect(jsonPath("$.active").value(true));
	}

	@Test
	void stateActionsOnUnknownTenantReturn404() throws Exception {
		UUID id = UUID.randomUUID();
		when(blockTenant.execute(id)).thenThrow(new TenantNotFoundException(id));
		when(deactivateTenant.execute(id)).thenThrow(new TenantNotFoundException(id));

		mvc.perform(post("/api/v1/tenants/{id}/block", id)).andExpect(status().isNotFound());
		mvc.perform(post("/api/v1/tenants/{id}/deactivate", id)).andExpect(status().isNotFound())
				.andExpect(jsonPath("$.status").value(404));
	}
}
