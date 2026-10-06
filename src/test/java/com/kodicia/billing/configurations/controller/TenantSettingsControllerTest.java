package com.kodicia.billing.configurations.controller;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.usecase.GetTenantSettings;
import com.kodicia.billing.configurations.usecase.PutTenantSettings;
import com.kodicia.billing.shared.GlobalExceptionHandler;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TenantSettingsController.class)
@Import(GlobalExceptionHandler.class)
class TenantSettingsControllerTest {

	static final UUID TENANT = UUID.randomUUID();
	static final String URL = "/api/v1/tenants/{tenant}/settings";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	GetTenantSettings getSettings;
	@MockitoBean
	PutTenantSettings putSettings;

	private static TenantSettings row(String url, String email) {
		TenantSettings s = TenantSettings.create(7L);
		s.replace(url, email);
		ReflectionTestUtils.setField(s, "id", 99L);
		ReflectionTestUtils.setField(s, "version", 2L);
		return s;
	}

	@Test
	void getReturnsAllNullDefaultsWhenNoRowYet() throws Exception {
		when(getSettings.execute(TENANT)).thenReturn(Optional.empty());

		mvc.perform(get(URL, TENANT)).andExpect(status().isOk())
				.andExpect(jsonPath("$.tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.webhookUrl").value((Object) null))
				.andExpect(jsonPath("$.notificationEmail").value((Object) null))
				.andExpect(jsonPath("$.updatedAt").value((Object) null))
				.andExpect(jsonPath("$.version").value((Object) null));
	}

	@Test
	void getReturnsStoredValuesAndNeverLeaksNumericId() throws Exception {
		when(getSettings.execute(TENANT)).thenReturn(Optional.of(row("https://hooks.test/x", "ops@test.com")));

		mvc.perform(get(URL, TENANT)).andExpect(status().isOk())
				.andExpect(jsonPath("$.webhookUrl").value("https://hooks.test/x"))
				.andExpect(jsonPath("$.notificationEmail").value("ops@test.com"))
				.andExpect(jsonPath("$.version").value(2))
				.andExpect(jsonPath("$.updatedAt").isNotEmpty())
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.tenantId").doesNotExist());
	}

	@Test
	void getUnknownTenantIs404ProblemDetail() throws Exception {
		when(getSettings.execute(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(get(URL, TENANT)).andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(404));
	}

	@Test
	void putUpsertsAndReturnsStoredValues() throws Exception {
		when(putSettings.execute(TENANT, "https://hooks.test/x", "ops@test.com"))
				.thenReturn(row("https://hooks.test/x", "ops@test.com"));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"webhookUrl\":\"https://hooks.test/x\",\"notificationEmail\":\"ops@test.com\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.webhookUrl").value("https://hooks.test/x"));
	}

	@Test
	void putWithNullsClearsFields() throws Exception {
		when(putSettings.execute(eq(TENANT), isNull(), isNull())).thenReturn(row(null, null));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"webhookUrl\":null,\"notificationEmail\":null}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.webhookUrl").value((Object) null));
		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isOk());
		verify(putSettings, org.mockito.Mockito.times(2)).execute(eq(TENANT), isNull(), isNull());
	}

	@Test
	void putRejectsNonHttpsWebhookUrls() throws Exception {
		for (String bad : new String[] { "http://hooks.test/x", "ftp://hooks.test/x", "hooks.test/x", "https://",
				"https://has space.test", "javascript:alert(1)", "" }) {
			mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
					.content("{\"webhookUrl\":\"" + bad + "\"}")).andExpect(status().isBadRequest());
		}
		verify(putSettings, never()).execute(any(), any(), any());
	}

	@Test
	void putRejectsOverlongWebhookUrl() throws Exception {
		String longUrl = "https://hooks.test/" + "a".repeat(490);

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"webhookUrl\":\"" + longUrl + "\"}")).andExpect(status().isBadRequest());
	}

	@Test
	void putRejectsInvalidOrBlankEmail() throws Exception {
		for (String bad : new String[] { "not-an-email", "", "   " }) {
			mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
					.content("{\"notificationEmail\":\"" + bad + "\"}")).andExpect(status().isBadRequest());
		}
		verify(putSettings, never()).execute(any(), any(), any());
	}

	@Test
	void putMalformedOrMissingBodyIs400() throws Exception {
		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{oops"))
				.andExpect(status().isBadRequest());
		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
	}

	@Test
	void putUnknownTenantIs404() throws Exception {
		when(putSettings.execute(eq(TENANT), any(), any())).thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isNotFound());
	}

	@Test
	void nonTenantUuidPathIs400() throws Exception {
		mvc.perform(get("/api/v1/tenants/not-a-uuid/settings")).andExpect(status().isBadRequest());
	}

	@Test
	void deletePostAndPatchAreNotAllowed() throws Exception {
		mvc.perform(delete(URL, TENANT)).andExpect(status().isMethodNotAllowed());
		mvc.perform(post(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isMethodNotAllowed());
		mvc.perform(patch(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isMethodNotAllowed());
	}
}
