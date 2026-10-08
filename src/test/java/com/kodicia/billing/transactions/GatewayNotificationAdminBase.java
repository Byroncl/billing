package com.kodicia.billing.transactions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/** Helpers of the admin tests of the notification URL and key (the platform API of the tenant gateways). */
abstract class GatewayNotificationAdminBase extends PayphoneTestSupport {

	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	com.kodicia.billing.roles.service.RoleAssignmentService roleAssignments;

	final tools.jackson.databind.ObjectMapper mapper = new tools.jackson.databind.ObjectMapper();

	AdminTokens adminTokens() {
		return new AdminTokens(platformUsers, accessTokens, encoder, roleAssignments);
	}

	String bearer() {
		return adminTokens().bearer();
	}

	static String gatewayPath(Merchant m) {
		return "/api/v1/tenants/" + m.tenant().getPublicId() + "/gateways/" + m.tenantGateway().getPublicId();
	}

	ResultActions rotate(Merchant m) throws Exception {
		return mvc.perform(post(gatewayPath(m) + "/notification-key").header("Authorization", bearer()));
	}

	ResultActions view(Merchant m) throws Exception {
		return mvc.perform(get(gatewayPath(m)).header("Authorization", bearer()));
	}

	JsonNode json(ResultActions actions) throws Exception {
		return mapper.readTree(actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
	}

	String storedKey(Merchant m) {
		tenantGateways.flush();
		return jdbc.queryForObject("select notification_key from tenant_gateways where id = ?", String.class,
				m.tenantGateway().getId());
	}

	ResultActions disableCapability(Merchant m, String capability) throws Exception {
		return mvc.perform(patch(gatewayPath(m)).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"disabledCapabilities\":[\"" + capability + "\"]}"));
	}

	/** The last path segment but one of a notification URL: the endpoint key. */
	static String keyOf(String url) {
		String[] parts = url.split("/");
		return parts[parts.length - 2];
	}
}
