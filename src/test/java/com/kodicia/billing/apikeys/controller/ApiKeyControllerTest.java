package com.kodicia.billing.apikeys.controller;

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

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyNotFoundException;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.domain.InvalidAllowedIpException;
import com.kodicia.billing.apikeys.domain.CreatedApiKey;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import com.kodicia.billing.apikeys.usecase.ActivateApiKey;
import com.kodicia.billing.apikeys.usecase.CreateApiKey;
import com.kodicia.billing.apikeys.usecase.DeactivateApiKey;
import com.kodicia.billing.apikeys.usecase.GetApiKey;
import com.kodicia.billing.apikeys.usecase.ListApiKeys;
import com.kodicia.billing.apikeys.usecase.RotateApiKeyPublicKey;
import com.kodicia.billing.apikeys.usecase.UpdateApiKey;
import com.kodicia.billing.shared.GlobalExceptionHandler;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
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

@WebMvcTest(ApiKeyController.class)
@Import(GlobalExceptionHandler.class)
class ApiKeyControllerTest {

	static final UUID TENANT = UUID.randomUUID();
	static final String BASE = "/api/v1/tenants/{tenant}/api-keys";
	static final String PUBLIC_KEY = "kod_pk_AbCdEfGhIjKlMnOpQrStUvWx";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	CreateApiKey createApiKey;
	@MockitoBean
	GetApiKey getApiKey;
	@MockitoBean
	ListApiKeys listApiKeys;
	@MockitoBean
	UpdateApiKey updateApiKey;
	@MockitoBean
	ActivateApiKey activateApiKey;
	@MockitoBean
	DeactivateApiKey deactivateApiKey;
	@MockitoBean
	RotateApiKeyPublicKey rotateApiKeyPublicKey;

	private static ApiKey key() {
		ApiKey k = ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ, ApiKeyScope.TRANSACTIONS_CREATE), null,
				"kod_abcdefgh", "SECRETHASHVALUE", Set.of(), PUBLIC_KEY);
		ReflectionTestUtils.setField(k, "id", 99L);
		ReflectionTestUtils.setField(k, "version", 3L);
		return k;
	}

	private static String future() {
		return Instant.now().plus(5, ChronoUnit.DAYS).toString();
	}

	@Test
	void createReturns201WithSecretOnceAndNeverLeaksHashOrNumericId() throws Exception {
		ApiKey k = key();
		when(createApiKey.execute(eq(TENANT), eq("ci"),
				eq(Set.of(ApiKeyScope.USERS_READ, ApiKeyScope.TRANSACTIONS_CREATE)), any(), any()))
				.thenReturn(new CreatedApiKey(k, "kod_RAWSECRET"));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"ci\",\"scopes\":[\"users:read\",\"transactions:create\"],\"expiresAt\":\""
						+ future() + "\"}"))
				.andExpect(status().isCreated())
				.andExpect(header().string("Location", "/api/v1/tenants/" + TENANT + "/api-keys/" + k.getPublicId()))
				.andExpect(jsonPath("$.publicId").value(k.getPublicId().toString()))
				.andExpect(jsonPath("$.tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.name").value("ci"))
				.andExpect(jsonPath("$.keyPrefix").value("kod_abcdefgh"))
				.andExpect(jsonPath("$.publicKey").value(PUBLIC_KEY))
				.andExpect(jsonPath("$.secret").value("kod_RAWSECRET"))
				.andExpect(jsonPath("$.scopes[0]").value("transactions:create"))
				.andExpect(jsonPath("$.scopes[1]").value("users:read"))
				.andExpect(jsonPath("$.active").value(true))
				.andExpect(jsonPath("$.lastUsedAt").doesNotExist())
				.andExpect(jsonPath("$.version").value(3))
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.keyHash").doesNotExist())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRETHASHVALUE"))));
	}

	@Test
	void createWithoutExpiresAtIsAllowed() throws Exception {
		ApiKey k = key();
		when(createApiKey.execute(eq(TENANT), eq("ci"), any(), isNull(), any())).thenReturn(new CreatedApiKey(k, "s"));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"ci\",\"scopes\":[\"users:read\"]}")).andExpect(status().isCreated());
	}

	@Test
	void createRejectsInvalidBodies() throws Exception {
		String[] bodies = {
				"{\"scopes\":[\"users:read\"]}",
				"{\"name\":\"  \",\"scopes\":[\"users:read\"]}",
				"{\"name\":\"" + "x".repeat(101) + "\",\"scopes\":[\"users:read\"]}",
				"{\"name\":\"ci\"}",
				"{\"name\":\"ci\",\"scopes\":[]}",
				"{\"name\":\"ci\",\"scopes\":[\"nope:read\"]}",
				"{\"name\":\"ci\",\"scopes\":[null]}",
				"{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"expiresAt\":\"2020-01-01T00:00:00Z\"}",
				"{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"expiresAt\":\"garbage\"}",
				"not json" };
		for (String body : bodies) {
			mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest())
					.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		}
		verify(createApiKey, never()).execute(any(), any(), any(), any(), any());
	}

	@Test
	void createForUnknownTenantReturns404() throws Exception {
		when(createApiKey.execute(eq(TENANT), any(), any(), any(), any())).thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"ci\",\"scopes\":[\"users:read\"]}"))
				.andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void getReturnsKeyWithoutSecretHashOrId() throws Exception {
		ApiKey k = key();
		when(getApiKey.execute(TENANT, k.getPublicId())).thenReturn(k);

		mvc.perform(get(BASE + "/{id}", TENANT, k.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(k.getPublicId().toString()))
				.andExpect(jsonPath("$.keyPrefix").value("kod_abcdefgh"))
				.andExpect(jsonPath("$.publicKey").value(PUBLIC_KEY))
				.andExpect(jsonPath("$.secret").doesNotExist())
				.andExpect(jsonPath("$.keyHash").doesNotExist())
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.expiresAt").doesNotExist());
	}

	@Test
	void getUnknownKeyReturns404ProblemDetail() throws Exception {
		UUID id = UUID.randomUUID();
		when(getApiKey.execute(TENANT, id)).thenThrow(new ApiKeyNotFoundException(id));

		mvc.perform(get(BASE + "/{id}", TENANT, id))
				.andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(404));
	}

	@Test
	void getWithMalformedUuidReturns400() throws Exception {
		mvc.perform(get(BASE + "/{id}", TENANT, "nope")).andExpect(status().isBadRequest());
	}

	@Test
	void listPassesFiltersAndPagingAndReturnsEnvelope() throws Exception {
		ApiKey k = key();
		Pageable pageable = PageRequest.of(1, 5, Sort.by("name"));
		Page<ApiKey> page = new PageImpl<>(List.of(k), pageable, 6);
		when(listApiKeys.execute(eq(TENANT), any(ApiKeyFilter.class), any(Pageable.class))).thenReturn(page);

		mvc.perform(get(BASE, TENANT).param("active", "true").param("name", "ci").param("scope", "users:read")
				.param("expired", "false").param("page", "1").param("size", "5").param("sort", "expiresAt,asc"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content[0].publicId").value(k.getPublicId().toString()))
				.andExpect(jsonPath("$.content[0].secret").doesNotExist())
				.andExpect(jsonPath("$.content[0].keyHash").doesNotExist())
				.andExpect(jsonPath("$.totalElements").value(6))
				.andExpect(jsonPath("$.totalPages").value(2));

		ArgumentCaptor<ApiKeyFilter> filter = ArgumentCaptor.forClass(ApiKeyFilter.class);
		ArgumentCaptor<Pageable> pg = ArgumentCaptor.forClass(Pageable.class);
		verify(listApiKeys).execute(eq(TENANT), filter.capture(), pg.capture());
		assertThat(filter.getValue()).isEqualTo(new ApiKeyFilter(true, "ci", ApiKeyScope.USERS_READ, false));
		assertThat(pg.getValue().getPageNumber()).isEqualTo(1);
		assertThat(pg.getValue().getPageSize()).isEqualTo(5);
		assertThat(pg.getValue().getSort().getOrderFor("expiresAt")).isNotNull();
	}

	@Test
	void listUsesDefaultsWhenNoParams() throws Exception {
		when(listApiKeys.execute(eq(TENANT), any(), any())).thenReturn(Page.empty());

		mvc.perform(get(BASE, TENANT)).andExpect(status().isOk());

		ArgumentCaptor<Pageable> pg = ArgumentCaptor.forClass(Pageable.class);
		verify(listApiKeys).execute(eq(TENANT), eq(new ApiKeyFilter(null, null, null, null)), pg.capture());
		assertThat(pg.getValue().getPageSize()).isEqualTo(20);
		assertThat(pg.getValue().getSort().getOrderFor("createdAt").isDescending()).isTrue();
	}

	@Test
	void listRejectsInvalidQueries() throws Exception {
		for (String[] p : new String[][] { { "sort", "keyHash,asc" }, { "sort", "id" }, { "sort", "name,sideways" },
				{ "size", "0" }, { "size", "101" }, { "page", "-1" }, { "scope", "bogus" }, { "active", "maybe" },
				{ "expired", "maybe" } }) {
			mvc.perform(get(BASE, TENANT).param(p[0], p[1])).andExpect(status().isBadRequest())
					.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		}
		verify(listApiKeys, never()).execute(any(), any(), any());
	}

	@Test
	void sortWhitelistAcceptsAllDocumentedFields() throws Exception {
		when(listApiKeys.execute(eq(TENANT), any(), any())).thenReturn(Page.empty());
		for (String f : List.of("name", "createdAt", "expiresAt", "lastUsedAt")) {
			mvc.perform(get(BASE, TENANT).param("sort", f + ",desc")).andExpect(status().isOk());
		}
	}

	@Test
	void patchUpdatesAndNeverReturnsSecret() throws Exception {
		ApiKey k = key();
		when(updateApiKey.execute(eq(TENANT), eq(k.getPublicId()), eq("new"), eq(Set.of(ApiKeyScope.GATEWAYS_READ)),
				isNull(), isNull())).thenReturn(k);

		mvc.perform(patch(BASE + "/{id}", TENANT, k.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"new\",\"scopes\":[\"gateways:read\"]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.secret").doesNotExist())
				.andExpect(jsonPath("$.keyHash").doesNotExist());
	}

	@Test
	void patchRejectsInvalidBodies() throws Exception {
		UUID id = UUID.randomUUID();
		String[] bodies = { "{\"name\":\" \"}", "{\"name\":\"" + "x".repeat(101) + "\"}", "{\"scopes\":[]}",
				"{\"scopes\":[\"bogus\"]}", "{\"expiresAt\":\"2020-01-01T00:00:00Z\"}" };
		for (String body : bodies) {
			mvc.perform(patch(BASE + "/{id}", TENANT, id).contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest());
		}
		verify(updateApiKey, never()).execute(any(), any(), any(), any(), any(), any());
	}

	@Test
	void createPassesAllowedIpsAndReturnsThemSorted() throws Exception {
		ApiKey k = ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ), null, "kod_abcdefgh", "SECRETHASHVALUE",
				Set.of("203.0.113.7/32", "10.0.0.0/8"), PUBLIC_KEY);
		when(createApiKey.execute(eq(TENANT), eq("ci"), any(), any(), eq(List.of("203.0.113.7", "10.0.0.0/8"))))
				.thenReturn(new CreatedApiKey(k, "kod_RAWSECRET"));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":[\"203.0.113.7\",\"10.0.0.0/8\"]}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.allowedIps[0]").value("10.0.0.0/8"))
				.andExpect(jsonPath("$.allowedIps[1]").value("203.0.113.7/32"))
				.andExpect(jsonPath("$.allowedIps.length()").value(2));
	}

	@Test
	void responsesAlwaysCarryAnAllowedIpsArray() throws Exception {
		ApiKey k = key();
		when(getApiKey.execute(TENANT, k.getPublicId())).thenReturn(k);

		mvc.perform(get(BASE + "/{id}", TENANT, k.getPublicId())).andExpect(status().isOk())
				.andExpect(jsonPath("$.allowedIps").isArray()).andExpect(jsonPath("$.allowedIps.length()").value(0));
	}

	@Test
	void invalidAllowedIpMapsTo400NamingTheValue() throws Exception {
		when(createApiKey.execute(eq(TENANT), any(), any(), any(), any()))
				.thenThrow(new InvalidAllowedIpException("example.com"));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":[\"example.com\"]}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("example.com")));
	}

	@Test
	void patchDistinguishesAbsentNullAndEmptyAllowedIps() throws Exception {
		ApiKey k = key();
		when(updateApiKey.execute(any(), any(), any(), any(), any(), any())).thenReturn(k);
		ArgumentCaptor<List<String>> ips = ArgumentCaptor.forClass(List.class);

		mvc.perform(patch(BASE + "/{id}", TENANT, k.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"x\"}")).andExpect(status().isOk());
		mvc.perform(patch(BASE + "/{id}", TENANT, k.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowedIps\":null}")).andExpect(status().isOk());
		mvc.perform(patch(BASE + "/{id}", TENANT, k.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowedIps\":[]}")).andExpect(status().isOk());
		mvc.perform(patch(BASE + "/{id}", TENANT, k.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowedIps\":[\"10.0.0.1\"]}")).andExpect(status().isOk());

		verify(updateApiKey, org.mockito.Mockito.times(4)).execute(any(), any(), any(), any(), any(), ips.capture());
		assertThat(ips.getAllValues().get(0)).isNull();
		assertThat(ips.getAllValues().get(1)).isNull();
		assertThat(ips.getAllValues().get(2)).isEmpty();
		assertThat(ips.getAllValues().get(3)).containsExactly("10.0.0.1");
	}

	@Test
	void malformedAllowedIpsBodiesAre400() throws Exception {
		String[] bodies = { "{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":\"10.0.0.1\"}",
				"{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":{\"a\":1}}" };
		for (String body : bodies) {
			mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest());
		}
		mvc.perform(patch(BASE + "/{id}", TENANT, UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowedIps\":\"10.0.0.1\"}")).andExpect(status().isBadRequest());
	}

	@Test
	void patchUnknownKeyReturns404() throws Exception {
		UUID id = UUID.randomUUID();
		when(updateApiKey.execute(eq(TENANT), eq(id), any(), any(), any(), any())).thenThrow(new ApiKeyNotFoundException(id));

		mvc.perform(patch(BASE + "/{id}", TENANT, id).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
				.andExpect(status().isNotFound());
	}

	@Test
	void activateAndDeactivateReturnKey() throws Exception {
		ApiKey k = key();
		k.deactivate();
		when(deactivateApiKey.execute(TENANT, k.getPublicId())).thenReturn(k);
		when(activateApiKey.execute(TENANT, k.getPublicId())).thenReturn(k);

		mvc.perform(post(BASE + "/{id}/deactivate", TENANT, k.getPublicId())).andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false)).andExpect(jsonPath("$.secret").doesNotExist());
		mvc.perform(post(BASE + "/{id}/activate", TENANT, k.getPublicId())).andExpect(status().isOk());
	}

	@Test
	void stateChangesOnUnknownKeyReturn404() throws Exception {
		UUID id = UUID.randomUUID();
		when(activateApiKey.execute(TENANT, id)).thenThrow(new ApiKeyNotFoundException(id));
		when(deactivateApiKey.execute(TENANT, id)).thenThrow(new ApiKeyNotFoundException(id));

		mvc.perform(post(BASE + "/{id}/activate", TENANT, id)).andExpect(status().isNotFound());
		mvc.perform(post(BASE + "/{id}/deactivate", TENANT, id)).andExpect(status().isNotFound());
	}

	@Test
	void deleteIsNotAllowed() throws Exception {
		mvc.perform(delete(BASE + "/{id}", TENANT, UUID.randomUUID())).andExpect(status().isMethodNotAllowed());
		mvc.perform(delete(BASE, TENANT)).andExpect(status().isMethodNotAllowed());
	}

	// ---- public key rotation ----

	@Test
	void rotateReturns200WithTheNewPublicKeyAndNoSecretHashOrId() throws Exception {
		ApiKey k = key();
		when(rotateApiKeyPublicKey.execute(TENANT, k.getPublicId())).thenReturn(k);

		mvc.perform(post(BASE + "/{id}/public-key", TENANT, k.getPublicId()))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.publicId").value(k.getPublicId().toString()))
				.andExpect(jsonPath("$.tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.publicKey").value(PUBLIC_KEY))
				.andExpect(jsonPath("$.keyPrefix").value("kod_abcdefgh"))
				.andExpect(jsonPath("$.secret").doesNotExist())
				.andExpect(jsonPath("$.keyHash").doesNotExist())
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRETHASHVALUE"))));
	}

	@Test
	void rotateUnknownKeyOrTenantReturns404() throws Exception {
		UUID id = UUID.randomUUID();
		when(rotateApiKeyPublicKey.execute(TENANT, id)).thenThrow(new ApiKeyNotFoundException(id));
		UUID otherTenant = UUID.randomUUID();
		when(rotateApiKeyPublicKey.execute(otherTenant, id)).thenThrow(new TenantNotFoundException(otherTenant));

		mvc.perform(post(BASE + "/{id}/public-key", TENANT, id)).andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		mvc.perform(post(BASE + "/{id}/public-key", otherTenant, id)).andExpect(status().isNotFound());
	}

	@Test
	void rotateWithMalformedIdIs400AndOnlyPostIsAllowed() throws Exception {
		mvc.perform(post(BASE + "/{id}/public-key", TENANT, "nope")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE + "/{id}/public-key", TENANT, UUID.randomUUID())).andExpect(status().isMethodNotAllowed());
		mvc.perform(delete(BASE + "/{id}/public-key", TENANT, UUID.randomUUID()))
				.andExpect(status().isMethodNotAllowed());
		verify(rotateApiKeyPublicKey, never()).execute(any(), any());
	}
}
