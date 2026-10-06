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

import com.kodicia.billing.configurations.domain.InvalidLimitsException;
import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.usecase.GetTenantLimits;
import com.kodicia.billing.configurations.usecase.PutTenantLimits;
import com.kodicia.billing.shared.GlobalExceptionHandler;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.math.BigDecimal;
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

@WebMvcTest(TenantLimitsController.class)
@Import(GlobalExceptionHandler.class)
class TenantLimitsControllerTest {

	static final UUID TENANT = UUID.randomUUID();
	static final String URL = "/api/v1/tenants/{tenant}/limits";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	GetTenantLimits getLimits;
	@MockitoBean
	PutTenantLimits putLimits;

	private static TenantLimits row(String max, Integer count, String monthly) {
		TenantLimits l = TenantLimits.create(7L);
		l.replace(max == null ? null : new BigDecimal(max), count, monthly == null ? null : new BigDecimal(monthly));
		ReflectionTestUtils.setField(l, "id", 99L);
		ReflectionTestUtils.setField(l, "version", 4L);
		return l;
	}

	private void assertPutIs400(String body) throws Exception {
		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isBadRequest());
	}

	@Test
	void getReturnsAllNullDefaultsWithUsdWhenNoRowYet() throws Exception {
		when(getLimits.execute(TENANT)).thenReturn(Optional.empty());

		mvc.perform(get(URL, TENANT)).andExpect(status().isOk())
				.andExpect(jsonPath("$.tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.currency").value("USD"))
				.andExpect(jsonPath("$.maxTransactionAmount").value((Object) null))
				.andExpect(jsonPath("$.monthlyTransactionCountLimit").value((Object) null))
				.andExpect(jsonPath("$.monthlyTransactionAmountLimit").value((Object) null))
				.andExpect(jsonPath("$.updatedAt").value((Object) null))
				.andExpect(jsonPath("$.version").value((Object) null));
	}

	@Test
	void getReturnsStoredValuesAndNeverLeaksNumericId() throws Exception {
		when(getLimits.execute(TENANT)).thenReturn(Optional.of(row("100.50", 20, "5000.00")));

		mvc.perform(get(URL, TENANT)).andExpect(status().isOk())
				.andExpect(jsonPath("$.currency").value("USD"))
				.andExpect(jsonPath("$.maxTransactionAmount").value(100.5))
				.andExpect(jsonPath("$.monthlyTransactionCountLimit").value(20))
				.andExpect(jsonPath("$.monthlyTransactionAmountLimit").value(5000.0))
				.andExpect(jsonPath("$.version").value(4))
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.tenantId").doesNotExist());
	}

	@Test
	void getUnknownTenantIs404ProblemDetail() throws Exception {
		when(getLimits.execute(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(get(URL, TENANT)).andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(404));
	}

	@Test
	void putUpsertsAndReturnsStoredValues() throws Exception {
		when(putLimits.execute(eq(TENANT), eq(new BigDecimal("100.50")), eq(20), eq(new BigDecimal("5000.00"))))
				.thenReturn(row("100.50", 20, "5000.00"));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content(
				"{\"maxTransactionAmount\":100.50,\"monthlyTransactionCountLimit\":20,\"monthlyTransactionAmountLimit\":5000.00}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.maxTransactionAmount").value(100.5))
				.andExpect(jsonPath("$.currency").value("USD"));
	}

	@Test
	void putWithNullsOrEmptyBodyClearsEveryLimit() throws Exception {
		when(putLimits.execute(eq(TENANT), isNull(), isNull(), isNull())).thenReturn(row(null, null, null));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content(
				"{\"maxTransactionAmount\":null,\"monthlyTransactionCountLimit\":null,\"monthlyTransactionAmountLimit\":null}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.maxTransactionAmount").value((Object) null));
		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isOk());
		verify(putLimits, org.mockito.Mockito.times(2)).execute(eq(TENANT), isNull(), isNull(), isNull());
	}

	@Test
	void putRejectsNonPositiveAmounts() throws Exception {
		assertPutIs400("{\"maxTransactionAmount\":0}");
		assertPutIs400("{\"maxTransactionAmount\":-1.00}");
		assertPutIs400("{\"monthlyTransactionAmountLimit\":0.00}");
		assertPutIs400("{\"monthlyTransactionAmountLimit\":-5}");
		verify(putLimits, never()).execute(any(), any(), any(), any());
	}

	@Test
	void putRejectsMoreThanTwoDecimalsAndTooManyIntegerDigits() throws Exception {
		assertPutIs400("{\"maxTransactionAmount\":10.555}");
		assertPutIs400("{\"monthlyTransactionAmountLimit\":10.001}");
		assertPutIs400("{\"maxTransactionAmount\":12345678901.00}");
		assertPutIs400("{\"monthlyTransactionAmountLimit\":1234567890123.00}");
		verify(putLimits, never()).execute(any(), any(), any(), any());
	}

	@Test
	void putAcceptsBoundaryDigitCounts() throws Exception {
		when(putLimits.execute(any(), any(), any(), any())).thenReturn(row("9999999999.99", null, null));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxTransactionAmount\":9999999999.99,\"monthlyTransactionAmountLimit\":999999999999.99}"))
				.andExpect(status().isOk());
	}

	@Test
	void putRejectsCountBelowOneOrNotAnInteger() throws Exception {
		assertPutIs400("{\"monthlyTransactionCountLimit\":0}");
		assertPutIs400("{\"monthlyTransactionCountLimit\":-3}");
		assertPutIs400("{\"monthlyTransactionCountLimit\":1.5}");
		assertPutIs400("{\"monthlyTransactionCountLimit\":\"many\"}");
		verify(putLimits, never()).execute(any(), any(), any(), any());
	}

	@Test
	void putCrossFieldViolationIs400ProblemDetail() throws Exception {
		when(putLimits.execute(any(), any(), any(), any())).thenThrow(new InvalidLimitsException(
				"maxTransactionAmount must not exceed monthlyTransactionAmountLimit"));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxTransactionAmount\":200.00,\"monthlyTransactionAmountLimit\":100.00}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("monthlyTransactionAmountLimit")));
	}

	@Test
	void putUnknownTenantIs404() throws Exception {
		when(putLimits.execute(eq(TENANT), any(), any(), any())).thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(put(URL, TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isNotFound());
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
