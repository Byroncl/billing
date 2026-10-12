package com.kodicia.billing.login;

import com.kodicia.billing.auth.TenantCors;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
	private final TenantRefreshService sessions;
	private final TenantCors cors;

	public LoginController(LoginService service, TenantRefreshService sessions, TenantCors cors) {
		this.service = service;
		this.sessions = sessions;
		this.cors = cors;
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
					+ "API (403); it opens the tenant portal (`/api/v1/tenant/**`, the Tenant API group). Every "
					+ "failure (unknown email, wrong password, inactive or blocked user, inactive or blocked tenant) "
					+ "is the same 401 `Invalid credentials.`.")
	public ResponseEntity<LoginResponse> tenantLogin(@Valid @RequestBody LoginRequest request,
			HttpServletRequest http, HttpServletResponse response) {
		IssuedAccessToken issued = service
				.login(LoginKind.TENANT, request.email(), request.password(), http.getRemoteAddr())
				.orElseThrow(InvalidCredentialsException::new);
		TenantRefreshService.Session session = sessions.startSession(issued.subject(), issued.tenantPublicId()).orElseThrow(
				InvalidCredentialsException::new);
		cors.apply(http, response, session.tenantId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(LoginResponse.from(issued, session.refresh()));
	}

	@PostMapping("/tenant/refresh")
	@Operation(summary = "Refresh a tenant session",
			description = "Exchanges the `refreshToken` of a tenant login (or of an earlier refresh) for a NEW access token and a "
					+ "NEW refresh token (rotation: send the new one next time). The user and its tenant must still be active "
					+ "and not blocked, and the password must not have changed since the token was issued; the roles are those "
					+ "the user holds now. A refresh token lives 7 days and a session at most 30 days from the login, after "
					+ "which the user must log in again. It is NOT an access token and is refused on every other endpoint. "
					+ "Every failure (malformed, forged, expired, an access token, inactive or blocked user or tenant, changed "
					+ "password) is the same 401 `Invalid refresh token.`. There is no logout: a refresh token cannot be "
					+ "revoked before it expires, except by deactivating or blocking the user or by changing the password.")
	public ResponseEntity<LoginResponse> tenantRefresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http,
			HttpServletResponse response) {
		TenantRefreshService.Refreshed refreshed = sessions.refresh(request.refreshToken());
		cors.apply(http, response, refreshed.session().tenantId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(LoginResponse.from(refreshed.access(), refreshed.session().refresh()));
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
