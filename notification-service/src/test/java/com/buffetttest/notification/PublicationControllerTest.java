package com.buffetttest.notification;

import static com.buffetttest.notification.PublicationMessageTest.JSON;
import static com.buffetttest.notification.PublicationMessageTest.example;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The internal publication API and its error bodies (decision record §30). */
class PublicationControllerTest {

	private final PublicationService publications = mock(PublicationService.class);
	private final AdminAlerts alerts = mock(AdminAlerts.class);
	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		mvc = MockMvcBuilders.standaloneSetup(new PublicationController(publications, alerts)).build();
	}

	@Test
	void anAcceptedPublicationAnswers202WithItsState() throws Exception {
		when(publications.accept(any())).thenReturn(new PublicationService.Accepted("SEL-2026W51-FULL", "ACCEPTED"));
		mvc.perform(post("/v1/publications").contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(example("notification-publish-request"))))
				.andExpect(status().isAccepted())
				.andExpect(content().json(JSON.writeValueAsString(example("notification-publish-accepted")), true));
	}

	@Test
	void errorsCarryTheirCode() throws Exception {
		doThrow(PublicationRejected.conflict()).when(publications).accept(any());
		mvc.perform(post("/v1/publications").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isConflict())
				.andExpect(content().json("{\"error\":\"PUBLICATION_CONFLICT\"}", true));

		doThrow(PublicationRejected.invalid("fixture")).when(publications).accept(any());
		mvc.perform(post("/v1/publications").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("{\"error\":\"INVALID_PUBLICATION\"}", true));
	}

	@Test
	void aBodyThatIsNotAJsonObjectIsInvalid() throws Exception {
		mvc.perform(post("/v1/publications").contentType(MediaType.APPLICATION_JSON).content("[1,"))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("{\"error\":\"INVALID_PUBLICATION\"}", true));
		verify(publications, never()).accept(any());
	}

	@Test
	void statusIsReadBySelectionId() throws Exception {
		when(publications.status("SEL-2026W51-FULL")).thenReturn(Optional.of(new PublicationService.Status(
				"SEL-2026W51-FULL", "POSTED", "2026-12-21T09:00:03+09:00", 1, null)));
		mvc.perform(get("/v1/publications/SEL-2026W51-FULL"))
				.andExpect(status().isOk())
				.andExpect(content().json(JSON.writeValueAsString(example("notification-publish-status")), true));

		when(publications.status("SEL-NONE")).thenReturn(Optional.empty());
		mvc.perform(get("/v1/publications/SEL-NONE"))
				.andExpect(status().isNotFound())
				.andExpect(content().json("{\"error\":\"PUBLICATION_NOT_FOUND\"}", true));
	}

	@Test
	void anAdminAlertIsAcceptedWithoutBody() throws Exception {
		mvc.perform(post("/v1/admin-alerts").contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(example("notification-admin-alert"))))
				.andExpect(status().isAccepted())
				.andExpect(content().string(""));
		verify(alerts).send(any());

		mvc.perform(post("/v1/admin-alerts").contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"TELEGRAM_FAILED\",\"batchId\":\"2026-W51\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("{\"error\":\"INVALID_ALERT\"}", true));
	}

	@Test
	void theRecoveryFinishedAlertIsAcceptedWithoutOccurredAt() throws Exception {
		// As the admin recovery sends it (backend #50).
		mvc.perform(post("/v1/admin-alerts").contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"RECOVERY_FINISHED\",\"batchId\":\"2026-W51\",\"reason\":\"ALREADY_DECIDED\","
						+ "\"evaluated\":3,\"total\":30,\"selectionStatus\":\"NOT_STARTED\"}"))
				.andExpect(status().isAccepted());
		verify(alerts).send(any());
	}
}
