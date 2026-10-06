package com.kodicia.billing.gateways.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.gateways.domain.DuplicateGatewayCodeException;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayNotFoundException;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import com.kodicia.billing.gateways.service.GatewayService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

@ExtendWith(MockitoExtension.class)
class GatewayUseCasesTest {

	@Mock
	GatewayService service;

	private static Gateway stripe() {
		return Gateway.create("STRIPE", "Stripe", "cards");
	}

	@Test
	void createChecksCodeAvailabilityAndPersistsActiveGateway() {
		when(service.save(any(Gateway.class))).thenAnswer(inv -> inv.getArgument(0));

		Gateway created = new CreateGateway(service).execute("STRIPE", "Stripe", "cards");

		verify(service).assertCodeAvailable("STRIPE");
		assertThat(created.getCode()).isEqualTo("STRIPE");
		assertThat(created.isActive()).isTrue();
		assertThat(created.getPublicId()).isNotNull();
	}

	@Test
	void createDoesNotSaveWhenCodeTaken() {
		doThrow(new DuplicateGatewayCodeException("STRIPE")).when(service).assertCodeAvailable("STRIPE");

		assertThatThrownBy(() -> new CreateGateway(service).execute("STRIPE", "Stripe", null))
				.isInstanceOf(DuplicateGatewayCodeException.class);
		verify(service, never()).save(any());
	}

	@Test
	void getAndListDelegate() {
		Gateway g = stripe();
		when(service.findOrThrow(g.getPublicId())).thenReturn(g);
		var page = new PageImpl<>(List.of(g));
		var filter = new GatewayFilter(null, null, null);
		var pageable = PageRequest.of(0, 20);
		when(service.search(filter, pageable)).thenReturn(page);

		assertThat(new GetGateway(service).execute(g.getPublicId())).isSameAs(g);
		assertThat(new ListGateways(service).execute(filter, pageable)).isSameAs(page);
	}

	@Test
	void getUnknownPropagatesNotFound() {
		UUID id = UUID.randomUUID();
		when(service.findOrThrow(id)).thenThrow(new GatewayNotFoundException(id));

		assertThatThrownBy(() -> new GetGateway(service).execute(id)).isInstanceOf(GatewayNotFoundException.class);
	}

	@Test
	void updateChangesNameAndDescriptionOnlyNeverCode() {
		Gateway g = stripe();
		when(service.findOrThrow(g.getPublicId())).thenReturn(g);
		when(service.save(g)).thenReturn(g);

		new UpdateGateway(service).execute(g.getPublicId(), "Stripe Inc", "new");

		assertThat(g.getName()).isEqualTo("Stripe Inc");
		assertThat(g.getDescription()).isEqualTo("new");
		assertThat(g.getCode()).isEqualTo("STRIPE");
	}

	@Test
	void activateAndDeactivateSaveOnlyOnRealChange() {
		Gateway g = stripe();
		when(service.findOrThrow(g.getPublicId())).thenReturn(g);

		new ActivateGateway(service).execute(g.getPublicId());
		verify(service, never()).save(any());

		new DeactivateGateway(service).execute(g.getPublicId());
		assertThat(g.isActive()).isFalse();
		verify(service).save(g);
	}
}
