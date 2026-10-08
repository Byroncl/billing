package com.kodicia.billing.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.ServletException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

/** The request id: accepted only in its safe shape, generated otherwise, in the MDC and the response header. */
@SpringBootTest
@AutoConfigureMockMvc
class RequestIdFilterTest {

	static final String SAFE = "[A-Za-z0-9._-]{1,64}";

	@Autowired
	MockMvc mvc;

	private final RequestIdFilter filter = new RequestIdFilter();

	private record Run(String header, String mdcDuringChain) {
	}

	private Run run(String incoming) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
		if (incoming != null) {
			request.addHeader(RequestIdFilter.HEADER, incoming);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<String> during = new AtomicReference<>();
		filter.doFilter(request, response, (req, res) -> during.set(MDC.get(RequestIdFilter.MDC_KEY)));
		assertThat(MDC.get(RequestIdFilter.MDC_KEY)).as("MDC cleared after the request").isNull();
		return new Run(response.getHeader(RequestIdFilter.HEADER), during.get());
	}

	@Test
	void aSafeIncomingIdIsKeptInTheMdcAndEchoedInTheHeader() throws Exception {
		Run run = run("abc-123._XYZ");
		assertThat(run.header()).isEqualTo("abc-123._XYZ");
		assertThat(run.mdcDuringChain()).isEqualTo("abc-123._XYZ");
		assertThat(run("a".repeat(64)).header()).hasSize(64);
	}

	@Test
	void anUnsafeOrMissingIdIsReplacedByAGeneratedSafeOne() throws Exception {
		List<String> unsafe = new ArrayList<>(List.of("a b", "a".repeat(65), "bad\r\nX-Injected: 1", "<script>", "",
				"ünï", "id;drop", "a/b"));
		for (String incoming : unsafe) {
			Run run = run(incoming);
			assertThat(run.header()).as(incoming).matches(SAFE).isNotEqualTo(incoming);
			assertThat(run.mdcDuringChain()).isEqualTo(run.header());
		}
		Run first = run(null);
		assertThat(first.header()).matches(SAFE);
		assertThat(run(null).header()).isNotEqualTo(first.header());
	}

	@Test
	void theMdcIsClearedEvenWhenTheChainFails() {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
		MockHttpServletResponse response = new MockHttpServletResponse();
		try {
			filter.doFilter(request, response, (req, res) -> {
				throw new ServletException("boom");
			});
		}
		catch (Exception expected) {
			// the failure propagates
		}
		assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
		assertThat(response.getHeader(RequestIdFilter.HEADER)).matches(SAFE);
	}

	@Test
	void theFilterIsRegisteredEveryResponseCarriesTheHeaderAndTheBodiesAreUntouched() throws Exception {
		String ok = mvc.perform(get("/api/v1/tenants").header(RequestIdFilter.HEADER, "client-id-1"))
				.andExpect(status().isUnauthorized()).andReturn().getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(ok).isEqualTo("client-id-1");
		var generated = mvc.perform(get("/api/v1/tenants").header(RequestIdFilter.HEADER, "bad id!"))
				.andExpect(status().isUnauthorized()).andReturn().getResponse();
		assertThat(generated.getHeader(RequestIdFilter.HEADER)).matches(SAFE).isNotEqualTo("bad id!");
		assertThat(generated.getContentAsString()).doesNotContain("requestId").doesNotContain("client-id-1");
		assertThat(mvc.perform(get("/does-not-exist")).andReturn().getResponse().getHeader(RequestIdFilter.HEADER))
				.matches(SAFE);
	}
}
