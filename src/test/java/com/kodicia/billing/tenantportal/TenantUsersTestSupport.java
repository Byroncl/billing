package com.kodicia.billing.tenantportal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.transactions.TenantPortalTestSupport;
import java.util.Arrays;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Shared helpers of the tenant user management tests (last-OWNER rule and portal user and role endpoints). */
public abstract class TenantUsersTestSupport extends TenantPortalTestSupport {

	static final String LAST_OWNER = "The last active OWNER of the tenant cannot lose the role, be deactivated or be blocked.";
	static final String OWNER_ONLY = "Only an OWNER can change an OWNER or give or remove the OWNER role.";
	static final String DENIED = "The required permission is missing.";
	static final String USERS = PORTAL + "/users";

	@Autowired
	TenantRepository tenantRepository;
	@Autowired
	jakarta.persistence.EntityManager entityManager;

	final ObjectMapper json = new ObjectMapper();

	Tenant newTenant() {
		return tenantRepository.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
	}

	static String roleIds(UUID... ids) {
		return "{\"roleIds\":[" + Arrays.stream(ids).map(id -> "\"" + id + "\"").collect(Collectors.joining(",")) + "]}";
	}

	JsonNode body(ResultActions actions) throws Exception {
		return json.readTree(actions.andReturn().getResponse().getContentAsString());
	}

	ResultActions send(String method, String uri, String auth, String content) throws Exception {
		var request = switch (method) {
			case "GET" -> get(uri);
			case "POST" -> post(uri);
			case "PUT" -> put(uri);
			case "PATCH" -> patch(uri);
			default -> delete(uri);
		};
		request.header("Authorization", auth);
		if (content != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(content);
		}
		ResultActions result = http.perform(request);
		// the request ran inside this test's transaction: write what it changed so the raw SQL reads below and the per-request
		// liveness check of the next call see it (in production every request is its own transaction)
		if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
			entityManager.flush();
		}
		return result;
	}

	private String adminAuthorization;

	/** The seeded platform SUPER_ADMIN token, minted once per test instance (threads share it). */
	synchronized String admin() {
		if (adminAuthorization == null) {
			adminAuthorization = adminBearer();
		}
		return adminAuthorization;
	}

	// the staff API (a platform SUPER_ADMIN token)
	ResultActions adminUserOp(Tenant tenant, UUID user, String op) throws Exception {
		return send("POST", "/api/v1/tenants/" + tenant.getPublicId() + "/users/" + user + "/" + op, admin(), null);
	}

	ResultActions adminSetRoles(Tenant tenant, UUID user, UUID... roles) throws Exception {
		return send("PUT", "/api/v1/tenants/" + tenant.getPublicId() + "/users/" + user + "/roles", admin(), roleIds(roles));
	}

	boolean holdsOwner(Long userId) {
		return sql.queryForObject("select count(*) from user_roles ur join roles r on r.id = ur.role_id where ur.user_id = ? "
				+ "and r.public_id = '00000000-0000-4000-8000-00000000b001'", Long.class, userId) > 0;
	}

	boolean activeAndNotBlocked(Long userId) {
		return sql.queryForObject("select count(*) from users where id = ? and is_active = true and is_blocked = false",
				Long.class, userId) > 0;
	}
}
