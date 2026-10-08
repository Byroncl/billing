package com.kodicia.billing.login;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public login endpoints (no token needed). Every failure is the same 401 {@link InvalidCredentialsException}. */
@Tag(name = "Authentication", description = "Log in to obtain a short-lived bearer access token.")
@RestController
@RequestMapping("/api/v1/auth")
public class LoginController {

	private final LoginService service;

	public LoginController(LoginService service) {
		this.service = service;
	}

	@PostMapping("/platform/login")
	@Operation(summary = "Platform login",
			description = "Logs in Kodicia staff (platform users). The returned token (`kind=platform`) authorizes the "
					+ "admin API as `Authorization: Bearer <accessToken>`. Every failure (unknown email, wrong "
					+ "password, inactive or blocked user) is the same 401 `Invalid credentials.`.")
	public ResponseEntity<LoginResponse> platformLogin(@Valid @RequestBody LoginRequest request,
			HttpServletRequest http) {
		return login(LoginKind.PLATFORM, request, http);
	}

	@PostMapping("/tenant/login")
	@Operation(summary = "Tenant user login",
			description = "Logs in a tenant's user. The returned token (`kind=tenant`) is not accepted by the admin "
					+ "API (403): nothing consumes tenant tokens yet, they are reserved for the tenant portal. Every "
					+ "failure (unknown email, wrong password, inactive or blocked user, inactive or blocked tenant) "
					+ "is the same 401 `Invalid credentials.`.")
	public ResponseEntity<LoginResponse> tenantLogin(@Valid @RequestBody LoginRequest request,
			HttpServletRequest http) {
		return login(LoginKind.TENANT, request, http);
	}

	/**
	 * The client address is the servlet container's remote address ONLY, never a forwarded header (spoofable): behind a
	 * proxy the deployment sets {@code server.forward-headers-strategy}, like for the rate limits.
	 */
	private ResponseEntity<LoginResponse> login(LoginKind kind, LoginRequest request, HttpServletRequest http) {
		IssuedAccessToken issued = service.login(kind, request.email(), request.password(), http.getRemoteAddr())
				.orElseThrow(InvalidCredentialsException::new);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(LoginResponse.from(issued));
	}
}
