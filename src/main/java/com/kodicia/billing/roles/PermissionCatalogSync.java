package com.kodicia.billing.roles;

import com.kodicia.billing.roles.domain.Permission;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.roles.repository.PermissionRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * Mirrors the permission catalog and the eight system roles of the CODE ({@link PermissionCatalog}) into the database at
 * startup, after Flyway (an {@link ApplicationRunner} runs once the context is up) and before the first-admin bootstrap
 * ({@code @Order}: this one is 10, {@code PlatformAdminBootstrap} is 20). Same philosophy as the gateway capabilities sync:
 * <ul>
 * <li>idempotent and safe twice or from several instances at once: every write is insert-if-absent or a conditional update,
 * the unique constraints decide a race and a lost race is harmless (it writes the same value);</li>
 * <li>NEVER deletes a permission or a role. A catalog row the code no longer declares is marked inactive (and is
 * reactivated if it comes back); descriptions are updated from code;</li>
 * <li>the permission set of every system role is re-synchronized to match the code EXACTLY: grants added to the set are
 * inserted, grants removed from it are deleted from the SYSTEM role only. Custom roles are never touched, and a role that
 * has the name of a system role but is not one is left alone (one WARN);</li>
 * <li>one INFO line per change ({@code Roles sync change: ...}) naming only scopes, codes and role names.</li>
 * </ul>
 * A failure never prevents startup: it is logged ONCE at WARN with the exception class only (driver text can carry a host
 * or a credential, so no message and no stack trace), and the next start tries again. An unreachable database at boot is
 * stopped, with its own message, by the datasource probe before this runner exists. Until the first run finishes, the
 * system roles may hold fewer permissions than the code says; the T40b enforcement fails closed (a missing permission is a
 * 403), never open.
 */
@Component
@Order(10)
public class PermissionCatalogSync implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(PermissionCatalogSync.class);

	private final PermissionRepository permissions;
	private final RoleRepository roles;
	private final PermissionCatalog catalog;
	private final Clock clock;

	public PermissionCatalogSync(PermissionRepository permissions, RoleRepository roles, PermissionCatalog catalog,
			Clock clock) {
		this.permissions = permissions;
		this.roles = roles;
		this.catalog = catalog;
		this.clock = clock;
	}

	/** What one pass changed; {@link #NONE} means the database already matched the code. */
	public record Result(int permissionsCreated, int permissionsUpdated, int permissionsDeactivated, int rolesCreated,
			int rolesUpdated, int grantsAdded, int grantsRemoved) {

		public static final Result NONE = new Result(0, 0, 0, 0, 0, 0, 0);

		public int changes() {
			return permissionsCreated + permissionsUpdated + permissionsDeactivated + rolesCreated + rolesUpdated
					+ grantsAdded + grantsRemoved;
		}
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			Result result = sync();
			log.info("Roles sync finished: {} changes", result.changes());
		}
		catch (RuntimeException e) {
			log.warn("Roles sync failed ({}); startup continues and the next start tries again", e.getClass().getSimpleName());
		}
	}

	/** One idempotent pass over the catalog of this application. */
	public Result sync() {
		return sync(catalog);
	}

	/** One idempotent pass over the given catalog; exceptions propagate (the runner turns them into one warning). */
	public Result sync(PermissionCatalog target) {
		Instant now = clock.instant();
		Counters counters = new Counters();
		Map<String, Long> idByKey = syncPermissions(target, now, counters);
		for (SystemRoleDef def : target.systemRoles()) {
			syncSystemRole(def, target, idByKey, now, counters);
		}
		return counters.result();
	}

	private Map<String, Long> syncPermissions(PermissionCatalog target, Instant now, Counters counters) {
		Map<String, Permission> stored = new HashMap<>();
		for (Permission p : permissions.findAll()) {
			stored.put(key(p.scope(), p.code()), p);
		}
		Map<String, Long> idByKey = new HashMap<>();
		for (PermissionDef def : target.permissions()) {
			String key = key(def.scope(), def.code());
			Permission row = stored.remove(key);
			if (row == null) {
				try {
					row = permissions.insert(def.scope(), def.code(), def.description(), now);
					counters.permissionsCreated++;
					change("created permission {} {}", def.scope(), def.code());
				}
				catch (DuplicateKeyException e) {
					// Another instance created it first: it wrote the same value, so only read it back.
					row = permissions.findByScopeAndCodes(def.scope(), List.of(def.code())).get(0);
				}
			}
			else if (!row.description().equals(def.description()) || !row.active()) {
				boolean reactivated = !row.active();
				if (permissions.update(row.id(), def.description(), true, now)) {
					counters.permissionsUpdated++;
					change(reactivated ? "reactivated permission {} {}" : "updated the description of permission {} {}",
							def.scope(), def.code());
				}
			}
			idByKey.put(key, row.id());
		}
		// What is left is no longer declared by the code: never deleted, only inactive.
		for (Permission removed : stored.values()) {
			if (removed.active() && permissions.update(removed.id(), removed.description(), false, now)) {
				counters.permissionsDeactivated++;
				change("deactivated permission {} {} (the code no longer declares it)", removed.scope(), removed.code());
			}
		}
		return idByKey;
	}

	private void syncSystemRole(SystemRoleDef def, PermissionCatalog target, Map<String, Long> idByKey, Instant now,
			Counters counters) {
		Optional<Role> existing = roles.findByName(def.scope(), null, def.name());
		Role role;
		if (existing.isEmpty()) {
			try {
				role = roles.insert(def.publicId(), def.scope(), null, def.name(), def.description(), true, now);
				counters.rolesCreated++;
				change("created system role {} {}", def.scope(), def.name());
			}
			catch (DuplicateKeyException e) {
				role = roles.findByName(def.scope(), null, def.name()).orElse(null);
				if (role == null) {
					log.warn("Roles sync: the system role {} {} could not be created and was skipped", def.scope(), def.name());
					return;
				}
			}
		}
		else {
			role = existing.get();
		}
		if (!role.system()) {
			log.warn("Roles sync: a role named {} {} exists and is not a system role; it is left untouched", def.scope(),
					def.name());
			return;
		}
		if (existing.isPresent() && !def.description().equals(role.description())
				&& roles.updateDescription(role.id(), def.description(), now)) {
			counters.rolesUpdated++;
			change("restored the description of system role {} {}", def.scope(), def.name());
		}
		Set<String> desired = target.codesGrantedTo(def);
		Map<String, Long> current = roles.grants(role.id());
		for (String code : desired) {
			Long permissionId = idByKey.get(key(def.scope(), code));
			if (!current.containsKey(code) && permissionId != null && roles.grant(role.id(), permissionId)) {
				counters.grantsAdded++;
				change("granted {} to system role {} {}", code, def.scope(), def.name());
			}
		}
		for (Map.Entry<String, Long> held : current.entrySet()) {
			if (!desired.contains(held.getKey()) && roles.revoke(role.id(), held.getValue()) > 0) {
				counters.grantsRemoved++;
				change("revoked {} from system role {} {}", held.getKey(), def.scope(), def.name());
			}
		}
	}

	private static void change(String message, Object... args) {
		log.info("Roles sync change: " + message, args);
	}

	private static String key(PermissionScope scope, String code) {
		return scope + "/" + code;
	}

	private static final class Counters {
		int permissionsCreated;
		int permissionsUpdated;
		int permissionsDeactivated;
		int rolesCreated;
		int rolesUpdated;
		int grantsAdded;
		int grantsRemoved;

		Result result() {
			return new Result(permissionsCreated, permissionsUpdated, permissionsDeactivated, rolesCreated, rolesUpdated,
					grantsAdded, grantsRemoved);
		}
	}
}
