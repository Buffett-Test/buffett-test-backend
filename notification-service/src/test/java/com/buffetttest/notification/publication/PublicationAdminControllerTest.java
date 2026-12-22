package com.buffetttest.notification.publication;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.buffetttest.notification.ApiErrors;
import com.buffetttest.notification.RequestRejected;

/** {@code POST /admin/publications/{selectionId}/resend} (backend #50): internal, not routed by the gateway. */
class PublicationAdminControllerTest {

	private final PublicationResends resends = mock(PublicationResends.class);
	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		mvc = MockMvcBuilders.standaloneSetup(new PublicationAdminController(resends))
				.setControllerAdvice(new ApiErrors()).build();
	}

	@Test
	void aResendAnswersWithItsJudgedState() throws Exception {
		when(resends.resend("SEL-1", false)).thenReturn(new PublicationResends.Result("SEL-1", 1, "POSTED", null));

		mvc.perform(post("/admin/publications/SEL-1/resend"))
				.andExpect(status().isOk())
				.andExpect(content().json("{\"selectionId\":\"SEL-1\",\"resend\":1,\"status\":\"POSTED\",\"errorCode\":null}",
						true));
	}

	@Test
	void theConfirmationIsTakenOnlyAsAnExplicitTrue() throws Exception {
		when(resends.resend("SEL-1", true)).thenReturn(new PublicationResends.Result("SEL-1", 2, "POSTED", null));
		when(resends.resend("SEL-1", false)).thenThrow(RequestRejected.confirmationRequired());

		mvc.perform(post("/admin/publications/SEL-1/resend").contentType(MediaType.APPLICATION_JSON)
				.content("{\"confirmedNotPosted\":true}")).andExpect(status().isOk());
		mvc.perform(post("/admin/publications/SEL-1/resend").contentType(MediaType.APPLICATION_JSON)
				.content("{\"confirmedNotPosted\":\"yes\"}"))
				.andExpect(status().isConflict())
				.andExpect(content().json("{\"error\":\"CONFIRMATION_REQUIRED\"}", true));
	}

	@Test
	void refusalsCarryTheirCode() throws Exception {
		when(resends.resend(anyString(), anyBoolean())).thenThrow(RequestRejected.alreadyPosted());
		mvc.perform(post("/admin/publications/SEL-1/resend"))
				.andExpect(status().isConflict())
				.andExpect(content().json("{\"error\":\"ALREADY_POSTED\"}", true));
	}

	@Test
	void anUnreadableBodyIsRefusedWithoutSending() throws Exception {
		mvc.perform(post("/admin/publications/SEL-1/resend").contentType(MediaType.APPLICATION_JSON).content("[1,"))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("{\"error\":\"INVALID_REQUEST\"}", true));
		verify(resends, never()).resend(anyString(), anyBoolean());
	}
}
