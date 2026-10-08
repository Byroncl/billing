package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.roles.domain.InvalidRoleException;
import com.kodicia.billing.roles.domain.LastSuperAdminException;
import com.kodicia.billing.roles.domain.RoleAssignmentNotAllowedException;
import com.kodicia.billing.roles.domain.RoleInUseException;
import com.kodicia.billing.roles.domain.RoleNameTakenException;
import com.kodicia.billing.roles.domain.RoleNotFoundException;
import com.kodicia.billing.roles.domain.RoleUserNotFoundException;
import com.kodicia.billing.roles.domain.SystemRoleImmutableException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * The HTTP mapping of the roles domain exceptions (T40b2), as a plain unit test of the advice: the coordinator-approved
 * table (not found 404; invalid and not allowed 422; taken, in use, system role and last SUPER_ADMIN 409) with FIXED texts.
 * Never the input, never an internal id.
 */
class RoleExceptionMappingTest {

	private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

	private record Case(RuntimeException exception, HttpStatus status, String detail) {
	}

	@Test
	void everyRoleDomainExceptionHasItsStatusAndItsFixedText() {
		List<Case> cases = List.of(
				new Case(new RoleNotFoundException(), HttpStatus.NOT_FOUND, "Role not found."),
				new Case(new RoleUserNotFoundException(), HttpStatus.NOT_FOUND, "User not found."),
				new Case(new InvalidRoleException("The name cannot contain control characters."),
						HttpStatus.UNPROCESSABLE_ENTITY, "The name cannot contain control characters."),
				new Case(new RoleAssignmentNotAllowedException("The role belongs to another tenant."),
						HttpStatus.UNPROCESSABLE_ENTITY, "The role belongs to another tenant."),
				new Case(new RoleNameTakenException(), HttpStatus.CONFLICT, "A role with this name already exists."),
				new Case(new RoleInUseException(), HttpStatus.CONFLICT, "The role is assigned to users and cannot be deleted."),
				new Case(new SystemRoleImmutableException(), HttpStatus.CONFLICT, "System roles cannot be changed or deleted."),
				new Case(new LastSuperAdminException(), HttpStatus.CONFLICT,
						"The last active SUPER_ADMIN cannot lose the role, be deactivated or be blocked."));
		for (Case c : cases) {
			ProblemDetail problem = handler.handleRoleDomain((com.kodicia.billing.roles.domain.RoleDomainException) c.exception());
			assertThat(problem.getStatus()).as(c.exception().getClass().getSimpleName()).isEqualTo(c.status().value());
			assertThat(problem.getDetail()).as(c.exception().getClass().getSimpleName()).isEqualTo(c.detail());
		}
	}

	@Test
	void theLastSuperAdminExceptionIsARoleDomainException() {
		assertThat(new LastSuperAdminException()).isInstanceOf(com.kodicia.billing.roles.domain.RoleDomainException.class);
	}
}
