package com.kodicia.billing.gateways.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.gateways.domain.DuplicateGatewayCodeException;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayNotFoundException;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import com.kodicia.billing.gateways.usecase.ActivateGateway;
import com.kodicia.billing.gateways.usecase.CreateGateway;
import com.kodicia.billing.gateways.usecase.DeactivateGateway;
import com.kodicia.billing.gateways.usecase.GetGateway;
import com.kodicia.billing.gateways.usecase.ListGateways;
import com.kodicia.billing.gateways.usecase.UpdateGateway;
import com.kodicia.billing.shared.GlobalExceptionHandler;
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

@WebMvcTest(GatewayController.class)
@Import({ GlobalExceptionHandler.class, GatewaysExceptionHandler.class })
class GatewayControllerTest {

	static final String BASE = "/api/v1/gateways";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	CreateGateway createGateway;
	@MockitoBean
	GetGateway getGateway;
	@MockitoBean
	ListGateways listGateways;
	@MockitoBean
	UpdateGateway updateGateway;
	@MockitoBean
	ActivateGateway activateGateway;
	@MockitoBean
	DeactivateGateway deactivateGateway;

	private static Gateway stripe() {
		Gateway g = Gateway.create("STRIPE", "Stripe", "cards");
		ReflectionTestUtils.setField(g, "id", 99L);
		ReflectionTestUtils.setField(g, "version", 2L);
		return g;
	}

	@Test
	void createReturns201WithoutNumericId() throws Exception {
		Gateway g = stripe();
		when(createGateway.execute("STRIPE", "Stripe", "cards")).thenReturn(g);

		mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content("{\"code\":\"STRIPE\",\"name\":\"Stripe\",\"description\":\"cards\"}"))
				.andExpect(status().isCreated())
				.andExpect(header().string("Location", BASE + "/" + g.getPublicId()))
				.andExpect(jsonPath("$.publicId").value(g.getPublicId().toString()))
				.andExpect(jsonPath("$.code").value("STRIPE"))
				.andExpect(jsonPath("$.name").value("Stripe"))
				.andExpect(jsonPath("$.active").value(true))
				.andExpect(jsonPath("$.version").value(2))
				.andExpect(jsonPath("$.id").doesNotExist());
	}

	@Test
	void createValidatesInput() throws Exception {
		String[] bad = { "{\"name\":\"Stripe\"}", "{\"code\":\"STRIPE\"}", "{\"code\":\" \",\"name\":\"S\"}",
				"{\"code\":\"lower case\",\"name\":\"S\"}", "{\"code\":\"" + "A".repeat(51) + "\",\"name\":\"S\"}",
				"{\"code\":\"STRIPE\",\"name\":\"" + "n".repeat(101) + "\"}",
				"{\"code\":\"STRIPE\",\"name\":\"S\",\"description\":\"" + "d".repeat(501) + "\"}" };
		for (String body : bad) {
			mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
		}
		verify(createGateway, never()).execute(any(), any(), any());
	}

	@Test
	void createWithDuplicateCodeReturns409() throws Exception {
		when(createGateway.execute(any(), any(), any())).thenThrow(new DuplicateGatewayCodeException("STRIPE"));

		mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content("{\"code\":\"STRIPE\",\"name\":\"Stripe\"}"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409));
	}

	@Test
	void getReturnsGatewayAndUnknownIs404AndMalformedIs400() throws Exception {
		Gateway g = stripe();
		UUID missing = UUID.randomUUID();
		when(getGateway.execute(g.getPublicId())).thenReturn(g);
		when(getGateway.execute(missing)).thenThrow(new GatewayNotFoundException(missing));

		mvc.perform(get(BASE + "/{id}", g.getPublicId())).andExpect(status().isOk())
				.andExpect(jsonPath("$.code").value("STRIPE")).andExpect(jsonPath("$.id").doesNotExist());
		mvc.perform(get(BASE + "/{id}", missing)).andExpect(status().isNotFound())
				.andExpect(jsonPath("$.status").value(404));
		mvc.perform(get(BASE + "/{id}", "nope")).andExpect(status().isBadRequest());
	}

	@Test
	void listReturnsEnvelopeAndPassesFiltersAndDefaults() throws Exception {
		Page<Gateway> page = new PageImpl<>(List.of(stripe()), PageRequest.of(0, 20), 1);
		when(listGateways.execute(any(GatewayFilter.class), any(Pageable.class))).thenReturn(page);

		mvc.perform(get(BASE).param("active", "true").param("code", "str").param("name", "Stripe"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content.length()").value(1))
				.andExpect(jsonPath("$.content[0].id").doesNotExist())
				.andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(20))
				.andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.totalPages").value(1));

		ArgumentCaptor<GatewayFilter> filter = ArgumentCaptor.forClass(GatewayFilter.class);
		ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
		verify(listGateways).execute(filter.capture(), pageable.capture());
		assertThat(filter.getValue()).isEqualTo(new GatewayFilter(true, "str", "Stripe"));
		assertThat(pageable.getValue().getSort())
				.isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
	}

	@Test
	void listRejectsBadPagingAndSortWith400() throws Exception {
		when(listGateways.execute(any(), any())).thenReturn(Page.empty());
		for (String[] bad : new String[][] { { "size", "101" }, { "page", "-1" }, { "sort", "password" },
				{ "sort", "name,sideways" } }) {
			mvc.perform(get(BASE).param(bad[0], bad[1])).andExpect(status().isBadRequest());
		}
		mvc.perform(get(BASE).param("sort", "code,asc")).andExpect(status().isOk());
	}

	@Test
	void patchUpdatesNameAndDescriptionAndIgnoresCode() throws Exception {
		Gateway g = stripe();
		when(updateGateway.execute(eq(g.getPublicId()), eq("New"), isNullString())).thenReturn(g);

		mvc.perform(patch(BASE + "/{id}", g.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"New\",\"code\":\"HACK\"}")).andExpect(status().isOk());
		mvc.perform(patch(BASE + "/{id}", g.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\" \"}")).andExpect(status().isBadRequest());
	}

	private static String isNullString() {
		return org.mockito.ArgumentMatchers.isNull();
	}

	@Test
	void activateAndDeactivateReturnGateway() throws Exception {
		Gateway g = stripe();
		when(activateGateway.execute(g.getPublicId())).thenReturn(g);
		when(deactivateGateway.execute(g.getPublicId())).thenReturn(g);

		mvc.perform(post(BASE + "/{id}/activate", g.getPublicId())).andExpect(status().isOk());
		mvc.perform(post(BASE + "/{id}/deactivate", g.getPublicId())).andExpect(status().isOk());
	}

	@Test
	void deleteIsNotAllowed() throws Exception {
		mvc.perform(delete(BASE + "/{id}", UUID.randomUUID())).andExpect(status().isMethodNotAllowed());
		mvc.perform(delete(BASE)).andExpect(status().isMethodNotAllowed());
	}
}
