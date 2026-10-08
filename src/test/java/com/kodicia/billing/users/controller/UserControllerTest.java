package com.kodicia.billing.users.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.shared.GlobalExceptionHandler;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.users.domain.DuplicateUserEmailException;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.domain.UserNotFoundException;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.usecase.ActivateUser;
import com.kodicia.billing.users.usecase.BlockUser;
import com.kodicia.billing.users.usecase.CreateUser;
import com.kodicia.billing.users.usecase.DeactivateUser;
import com.kodicia.billing.users.usecase.GetUser;
import com.kodicia.billing.users.usecase.ListUsers;
import com.kodicia.billing.users.usecase.UnblockUser;
import com.kodicia.billing.users.usecase.UpdateUser;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(UserController.class)
@Import(GlobalExceptionHandler.class)
class UserControllerTest {

	static final UUID TENANT = UUID.randomUUID();
	static final String BASE = "/api/v1/tenants/{tenant}/users";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	CreateUser createUser;
	@MockitoBean
	GetUser getUser;
	@MockitoBean
	ListUsers listUsers;
	@MockitoBean
	UpdateUser updateUser;
	@MockitoBean
	ActivateUser activateUser;
	@MockitoBean
	DeactivateUser deactivateUser;
	@MockitoBean
	BlockUser blockUser;
	@MockitoBean
	UnblockUser unblockUser;
	@MockitoBean
	com.kodicia.billing.roles.service.RoleNameLookup roleNames;

	private static User ana() {
		User user = User.create(7L, "ana@example.com", "$2a$10$SECRETHASHVALUE", "Ana", "Lopez", "555",
				"http://p/a.png");
		ReflectionTestUtils.setField(user, "id", 99L);
		ReflectionTestUtils.setField(user, "version", 3L);
		return user;
	}

	private static final String CREATE_BODY = "{\"email\":\"ana@example.com\",\"password\":\"secret-pass\","
			+ "\"firstName\":\"Ana\",\"lastName\":\"Lopez\",\"phone\":\"555\",\"profilePhotoUrl\":\"http://p/a.png\"}";

	@Test
	void createReturns201WithBodyAndNeverLeaksPasswordOrNumericId() throws Exception {
		User user = ana();
		when(createUser.execute(TENANT, "ana@example.com", "secret-pass", "Ana", "Lopez", "555", "http://p/a.png", null))
				.thenReturn(user);

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
				.andExpect(status().isCreated())
				.andExpect(header().string("Location",
						"/api/v1/tenants/" + TENANT + "/users/" + user.getPublicId()))
				.andExpect(jsonPath("$.publicId").value(user.getPublicId().toString()))
				.andExpect(jsonPath("$.tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.email").value("ana@example.com"))
				.andExpect(jsonPath("$.firstName").value("Ana"))
				.andExpect(jsonPath("$.lastName").value("Lopez"))
				.andExpect(jsonPath("$.phone").value("555"))
				.andExpect(jsonPath("$.profilePhotoUrl").value("http://p/a.png"))
				.andExpect(jsonPath("$.active").value(true))
				.andExpect(jsonPath("$.blocked").value(false))
				.andExpect(jsonPath("$.emailVerifiedAt").doesNotExist())
				.andExpect(jsonPath("$.version").value(3))
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.tenantId").doesNotExist())
				.andExpect(jsonPath("$.password").doesNotExist())
				.andExpect(jsonPath("$.passwordHash").doesNotExist())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRETHASH"))))
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret-pass"))));
	}

	@Test
	void createValidatesInput() throws Exception {
		String[] bad = {
				"{\"email\":\"ana@example.com\",\"password\":\"short\",\"firstName\":\"A\",\"lastName\":\"B\"}",
				"{\"email\":\"ana@example.com\",\"password\":\"" + "x".repeat(73) + "\",\"firstName\":\"A\",\"lastName\":\"B\"}",
				"{\"email\":\"ana@example.com\",\"password\":\"" + "é".repeat(40) + "\",\"firstName\":\"A\",\"lastName\":\"B\"}",
				"{\"email\":\"nope\",\"password\":\"secret-pass\",\"firstName\":\"A\",\"lastName\":\"B\"}",
				"{\"password\":\"secret-pass\",\"firstName\":\"A\",\"lastName\":\"B\"}",
				"{\"email\":\"a@b.com\",\"firstName\":\"A\",\"lastName\":\"B\"}",
				"{\"email\":\"a@b.com\",\"password\":\"secret-pass\",\"lastName\":\"B\"}",
				"{\"email\":\"a@b.com\",\"password\":\"secret-pass\",\"firstName\":\"A\",\"lastName\":\" \"}",
				"{\"email\":\"a@b.com\",\"password\":\"secret-pass\",\"firstName\":\"A\",\"lastName\":\"B\",\"phone\":\""
						+ "1".repeat(31) + "\"}" };
		for (String body : bad) {
			mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.status").value(400));
		}
		verify(createUser, never()).execute(any(), any(), any(), any(), any(), any(), any(), any());
	}

	@Test
	void createAcceptsPasswordOfExactly72Characters() throws Exception {
		when(createUser.execute(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(ana());

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(
				"{\"email\":\"a@b.com\",\"password\":\"" + "x".repeat(72) + "\",\"firstName\":\"A\",\"lastName\":\"B\"}"))
				.andExpect(status().isCreated());
	}

	@Test
	void createWithDuplicateEmailReturns409() throws Exception {
		when(createUser.execute(any(), any(), any(), any(), any(), any(), any(), any()))
				.thenThrow(new DuplicateUserEmailException("ana@example.com"));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409));
	}

	@Test
	void createUnderUnknownTenantReturns404() throws Exception {
		when(createUser.execute(any(), any(), any(), any(), any(), any(), any(), any()))
				.thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.status").value(404));
	}

	@Test
	void getReturnsUser() throws Exception {
		User user = ana();
		when(getUser.execute(TENANT, user.getPublicId())).thenReturn(user);

		mvc.perform(get(BASE + "/{id}", TENANT, user.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(user.getPublicId().toString()))
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.passwordHash").doesNotExist());
	}

	@Test
	void getUserOfAnotherTenantOrUnknownReturns404() throws Exception {
		UUID id = UUID.randomUUID();
		when(getUser.execute(TENANT, id)).thenThrow(new UserNotFoundException(id));

		mvc.perform(get(BASE + "/{id}", TENANT, id)).andExpect(status().isNotFound());
	}

	@Test
	void getWithMalformedIdReturns400() throws Exception {
		mvc.perform(get(BASE + "/{id}", TENANT, "not-a-uuid")).andExpect(status().isBadRequest());
	}

	@Test
	void listReturnsEnvelopeWithDefaultsAndNoSensitiveFields() throws Exception {
		Pageable pageable = PageRequest.of(0, 20);
		Page<User> page = new PageImpl<>(List.of(ana()), pageable, 1);
		when(listUsers.execute(eq(TENANT), any(UserFilter.class), any(Pageable.class))).thenReturn(page);

		mvc.perform(get(BASE, TENANT))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content.length()").value(1))
				.andExpect(jsonPath("$.content[0].tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.content[0].id").doesNotExist())
				.andExpect(jsonPath("$.content[0].passwordHash").doesNotExist())
				.andExpect(jsonPath("$.page").value(0))
				.andExpect(jsonPath("$.size").value(20))
				.andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.totalPages").value(1));

		ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
		ArgumentCaptor<UserFilter> filterCaptor = ArgumentCaptor.forClass(UserFilter.class);
		verify(listUsers).execute(eq(TENANT), filterCaptor.capture(), pageableCaptor.capture());
		assertThat(filterCaptor.getValue()).isEqualTo(new UserFilter(null, null, null, null, null, null));
		assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(20);
		assertThat(pageableCaptor.getValue().getSort()).isEqualTo(
				Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
	}

	@Test
	void listPassesFiltersPagingAndSort() throws Exception {
		when(listUsers.execute(any(), any(), any())).thenReturn(Page.empty());

		mvc.perform(get(BASE, TENANT).param("active", "true").param("blocked", "false").param("name", "ana")
				.param("email", "example").param("createdFrom", "2026-01-01T00:00:00Z")
				.param("createdTo", "2026-02-01T00:00:00Z").param("page", "2").param("size", "100")
				.param("sort", "lastName,asc"))
				.andExpect(status().isOk());

		ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
		ArgumentCaptor<UserFilter> filterCaptor = ArgumentCaptor.forClass(UserFilter.class);
		verify(listUsers).execute(eq(TENANT), filterCaptor.capture(), pageableCaptor.capture());
		assertThat(filterCaptor.getValue()).isEqualTo(new UserFilter(true, false, "ana", "example",
				Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-02-01T00:00:00Z")));
		assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(2);
		assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(100);
		assertThat(pageableCaptor.getValue().getSort())
				.isEqualTo(Sort.by(Sort.Order.asc("lastName"), Sort.Order.asc("id")));
	}

	@Test
	void listAcceptsEverySortableField() throws Exception {
		when(listUsers.execute(any(), any(), any())).thenReturn(Page.empty());
		for (String field : new String[] { "firstName", "lastName", "email", "createdAt", "updatedAt" }) {
			mvc.perform(get(BASE, TENANT).param("sort", field)).andExpect(status().isOk());
		}
	}

	@Test
	void listRejectsBadPagingAndSortWith400() throws Exception {
		for (String[] bad : new String[][] { { "size", "101" }, { "size", "0" }, { "size", "-1" }, { "page", "-1" },
				{ "page", "abc" }, { "sort", "passwordHash,asc" }, { "sort", "id" }, { "sort", "email,sideways" },
				{ "sort", "email,asc,x" } }) {
			mvc.perform(get(BASE, TENANT).param(bad[0], bad[1]))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.status").value(400));
		}
		verify(listUsers, never()).execute(any(), any(), any());
	}

	@Test
	void listRejectsInvalidBooleanOrDateWith400() throws Exception {
		mvc.perform(get(BASE, TENANT).param("active", "maybe")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE, TENANT).param("blocked", "2")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE, TENANT).param("createdFrom", "yesterday")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE, TENANT).param("createdTo", "2026-13-45")).andExpect(status().isBadRequest());
	}

	@Test
	void listUnderUnknownTenantReturns404() throws Exception {
		when(listUsers.execute(any(), any(), any())).thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(get(BASE, TENANT)).andExpect(status().isNotFound());
	}

	@Test
	void patchAppliesPartialUpdate() throws Exception {
		User user = ana();
		when(updateUser.execute(eq(TENANT), eq(user.getPublicId()), eq("Anna"), isNull(), isNull(), isNull(),
				eq("new@example.com"))).thenReturn(user);

		mvc.perform(patch(BASE + "/{id}", TENANT, user.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"firstName\":\"Anna\",\"email\":\"new@example.com\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(user.getPublicId().toString()));
	}

	@Test
	void patchIgnoresPasswordFieldAndNeverPassesItOn() throws Exception {
		User user = ana();
		when(updateUser.execute(any(), any(), any(), any(), any(), any(), any())).thenReturn(user);

		mvc.perform(patch(BASE + "/{id}", TENANT, user.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"password\":\"hacked-pass\",\"lastName\":\"Perez\"}"))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("hacked"))));
	}

	@Test
	void patchValidatesInput() throws Exception {
		for (String body : new String[] { "{\"firstName\":\" \"}", "{\"lastName\":\" \"}", "{\"email\":\"nope\"}",
				"{\"phone\":\"" + "1".repeat(31) + "\"}", "{\"profilePhotoUrl\":\"" + "u".repeat(501) + "\"}" }) {
			mvc.perform(patch(BASE + "/{id}", TENANT, UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
					.content(body)).andExpect(status().isBadRequest());
		}
	}

	@Test
	void patchWithDuplicateEmailReturns409() throws Exception {
		when(updateUser.execute(any(), any(), any(), any(), any(), any(), any()))
				.thenThrow(new DuplicateUserEmailException("taken@example.com"));

		mvc.perform(patch(BASE + "/{id}", TENANT, UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"taken@example.com\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409));
	}

	@Test
	void patchUserOfAnotherTenantReturns404() throws Exception {
		UUID id = UUID.randomUUID();
		when(updateUser.execute(any(), any(), any(), any(), any(), any(), any()))
				.thenThrow(new UserNotFoundException(id));

		mvc.perform(patch(BASE + "/{id}", TENANT, id).contentType(MediaType.APPLICATION_JSON)
				.content("{\"firstName\":\"X\"}")).andExpect(status().isNotFound());
	}

	@Test
	void deleteIsNotAllowed() throws Exception {
		mvc.perform(delete(BASE + "/{id}", TENANT, UUID.randomUUID())).andExpect(status().isMethodNotAllowed());
	}

	@Test
	void changePasswordEndpointDoesNotExist() throws Exception {
		mvc.perform(post(BASE + "/{id}/password", TENANT, UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{}")).andExpect(status().is4xxClientError());
	}

	@Test
	void activateAndDeactivateReturnUser() throws Exception {
		User user = ana();
		user.deactivate();
		when(deactivateUser.execute(TENANT, user.getPublicId())).thenReturn(user);
		when(activateUser.execute(TENANT, user.getPublicId())).thenAnswer(inv -> {
			user.activate();
			return user;
		});

		mvc.perform(post(BASE + "/{id}/deactivate", TENANT, user.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false))
				.andExpect(jsonPath("$.blocked").value(false));
		mvc.perform(post(BASE + "/{id}/activate", TENANT, user.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(true));
	}

	@Test
	void blockAndUnblockReturnUserWithBothFlags() throws Exception {
		User user = ana();
		when(blockUser.execute(TENANT, user.getPublicId())).thenAnswer(inv -> {
			user.block();
			return user;
		});
		when(unblockUser.execute(TENANT, user.getPublicId())).thenAnswer(inv -> {
			user.unblock();
			return user;
		});

		mvc.perform(post(BASE + "/{id}/block", TENANT, user.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.blocked").value(true))
				.andExpect(jsonPath("$.active").value(true));
		mvc.perform(post(BASE + "/{id}/unblock", TENANT, user.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.blocked").value(false));
	}

	@Test
	void stateChangeOnUnknownUserReturns404() throws Exception {
		UUID id = UUID.randomUUID();
		when(blockUser.execute(TENANT, id)).thenThrow(new UserNotFoundException(id));

		mvc.perform(post(BASE + "/{id}/block", TENANT, id)).andExpect(status().isNotFound());
	}
}
