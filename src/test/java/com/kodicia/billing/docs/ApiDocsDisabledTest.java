package com.kodicia.billing.docs;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** DOCS_ENABLED=false switches off both the OpenAPI JSON and the Scalar page. */
@SpringBootTest(properties = "DOCS_ENABLED=false")
@AutoConfigureMockMvc
class ApiDocsDisabledTest {

	@Autowired
	MockMvc mvc;

	@Test
	void openApiJsonIsNotServed() throws Exception {
		mvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
		mvc.perform(get("/v3/api-docs/merchant")).andExpect(status().isNotFound());
		mvc.perform(get("/v3/api-docs/admin")).andExpect(status().isNotFound());
		mvc.perform(get("/v3/api-docs/widget")).andExpect(status().isNotFound());
	}

	@Test
	void scalarPageIsNotServed() throws Exception {
		mvc.perform(get("/scalar")).andExpect(status().isNotFound());
	}
}
