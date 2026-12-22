package com.buffetttest.evaluation.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProcessorJobTest {

	@Test
	void aJobIsReadOnlyWithAKnownStatusAndTheDocumentItsStatusPromises() {
		assertThrows(IllegalStateException.class, () -> ProcessorJob.of(Map.of("jobId", "J", "status", "LOST")));
		assertThrows(IllegalStateException.class, () -> ProcessorJob.of(Map.of("jobId", "J")));
		assertThrows(IllegalStateException.class, () -> ProcessorJob.of(Map.of("jobId", "J", "status", "COMPLETED")));
		assertThrows(IllegalStateException.class, () -> ProcessorJob.of(Map.of("jobId", "J", "status", "FAILED")));

		ProcessorJob running = ProcessorJob.of(Map.of("jobId", "J", "status", "RUNNING"));
		assertFalse(running.finished());
		ProcessorJob done = ProcessorJob.of(Map.of("jobId", "J", "status", "COMPLETED", "result", Map.of("a", 1)));
		assertTrue(done.completed());
		assertEquals(Map.of("a", 1), done.result());
	}

	@Test
	void onlyAnInvalidInputFailureIsNotWorthAnotherAttempt() {
		assertFalse(failed("INPUT_INVALID").mayPassOnRetry());
		assertTrue(failed("LLM_UNAVAILABLE").mayPassOnRetry());
	}

	private static ProcessorJob failed(String code) {
		return ProcessorJob.of(Map.of("jobId", "J", "status", "FAILED", "error", Map.of("code", code)));
	}
}
