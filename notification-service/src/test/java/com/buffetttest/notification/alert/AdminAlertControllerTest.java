package com.buffetttest.notification.alert;

import static com.buffetttest.notification.Examples.JSON;
import static com.buffetttest.notification.Examples.example;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.buffetttest.notification.ApiErrors;

/** The internal admin-alert API and its error bodies (decision record §30). */
class AdminAlertControllerTest {

	private final AdminAlerts alerts = mock(AdminAlerts.class);
	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		mvc = MockMvcBuilders.standaloneSetup(new AdminAlertController(alerts))
				.setControllerAdvice(new ApiErrors()).build();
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

	@Test
	void anUnreadableAlertIsAnInvalidAlert() throws Exception {
		mvc.perform(post("/v1/admin-alerts").contentType(MediaType.APPLICATION_JSON).content("{"))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("{\"error\":\"INVALID_ALERT\"}", true));
	}
}
