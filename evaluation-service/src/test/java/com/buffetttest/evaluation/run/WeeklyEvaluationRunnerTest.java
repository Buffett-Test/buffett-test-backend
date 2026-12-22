package com.buffetttest.evaluation.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;


class WeeklyEvaluationRunnerTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final LocalDate PRICE_DATE = WINDOW.requestedPriceDate();
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(), List.of());
	private static final String BATCH_ID = BATCH.batchId();
	private static final Map<String, Object> SNAPSHOT = Map.of("schemaVersion", 2, "companyId", "A",
			"snapshotId", "SN-A", "asOf", WINDOW.asOf().toString(), "priceDate", PRICE_DATE.toString());

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final EvaluationClients clients = mock(EvaluationClients.class);
	private final WeeklyEvaluationRunner runner = new WeeklyEvaluationRunner(store, clients,
			Clock.systemUTC(), duration -> { }, Duration.ofSeconds(10), Duration.ofHours(3));

	@Test
	void rejectsWrongCutoffBeforeRegisteringOrInvokingServices() {
		EvaluationBatch wrong = new EvaluationBatch(BATCH_ID, BATCH.asOf().plusDays(1), List.of());
		assertThrows(IllegalArgumentException.class, () -> runner.prepare(wrong, WINDOW, PRICE_DATE, List.of("A")));
		verifyNoInteractions(store, clients);
	}

	@Test
	void registersBatchBeforePreparingSnapshots() {
		runner.prepare(BATCH, WINDOW, PRICE_DATE, List.of("A"));
		InOrder calls = inOrder(store, clients);
		calls.verify(store).register(BATCH, PRICE_DATE);
		calls.verify(clients).prepareSnapshots(WINDOW, PRICE_DATE, List.of("A"));
	}

	@Test
	void submitsThePinnedEvaluationIdAndStoresProcessorAcknowledgement() {
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(clients.getSnapshot("SN-A")).thenReturn(SNAPSHOT);
		when(store.pinSmall(eq(BATCH_ID), eq("A"), eq("SN-A"), anyString()))
				.thenReturn(new SmallTarget("SN-A", "EV-pinned", null));
		when(clients.submitSmall(BATCH, "A", "EV-pinned", "SN-A", SNAPSHOT, null)).thenReturn("JOB-A");

		assertEquals("JOB-A", runner.startSmall(BATCH, "A", "SN-A"));

		InOrder calls = inOrder(store, clients);
		calls.verify(store).pinSmall(eq(BATCH_ID), eq("A"), eq("SN-A"), anyString());
		calls.verify(clients).submitSmall(BATCH, "A", "EV-pinned", "SN-A", SNAPSHOT, null);
		calls.verify(store).saveSmallJob("EV-pinned", "JOB-A");
	}

	@Test
	void smallBatchPreservesAnAcceptedJobWhenAnotherSubmissionIsUnconfirmed() {
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(clients.getSnapshot("SN-A")).thenReturn(SNAPSHOT);
		when(clients.getSnapshot("SN-B")).thenThrow(new IllegalStateException("fixture not found"));
		when(store.pinSmall(eq(BATCH_ID), eq("A"), eq("SN-A"), anyString()))
				.thenReturn(new SmallTarget("SN-A", "EV-A", null));
		when(clients.submitSmall(BATCH, "A", "EV-A", "SN-A", SNAPSHOT, null)).thenReturn("JOB-A");

		var outcomes = runner.startSmallBatch(BATCH, Map.of("A", "SN-A", "B", "SN-B"));

		assertEquals("JOB-A", outcomes.get("A").jobId());
		assertNull(outcomes.get("A").submissionError());
		assertNull(outcomes.get("B").jobId());
		assertEquals("IllegalStateException", outcomes.get("B").submissionError());
	}

	@Test
	void rejectsChangingAnAlreadyPinnedSnapshot() {
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(clients.getSnapshot("SN-A")).thenReturn(SNAPSHOT);
		when(store.pinSmall(eq(BATCH_ID), eq("A"), eq("SN-A"), anyString()))
				.thenReturn(new SmallTarget("SN-prior", "EV-prior", "JOB-prior"));

		assertThrows(IllegalStateException.class, () -> runner.startSmall(BATCH, "A", "SN-A"));
		verify(clients).getSnapshot("SN-A");
		verifyNoMoreInteractions(clients);
	}

	@Test
	void recoveryUsesANewEvaluationIdAndTheSameSnapshotAfterConfirmedFailure() {
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(store.smallTarget(BATCH_ID, "A")).thenReturn(new SmallTarget("SN-A", "EV-old", "JOB-old"));
		when(clients.getJob("JOB-old")).thenReturn(ProcessorJob.of(Map.of("status", "FAILED", "error", Map.of("code", "LLM_RESULT_LOST"))));
		when(clients.getSnapshot("SN-A")).thenReturn(SNAPSHOT);
		when(clients.submitSmall(eq(BATCH), eq("A"), anyString(), eq("SN-A"), eq(SNAPSHOT), any())).thenReturn("JOB-new");

		assertEquals("JOB-new", runner.recoverSmall(BATCH, "A", "EV-old"));

		var evaluationId = ArgumentCaptor.forClass(String.class);
		InOrder calls = inOrder(store, clients);
		calls.verify(clients).getJob("JOB-old");
		calls.verify(store).replaceSmallEvaluation(eq(BATCH_ID), eq("A"), eq("EV-old"), evaluationId.capture());
		assertNotEquals("EV-old", evaluationId.getValue());
		calls.verify(clients).submitSmall(BATCH, "A", evaluationId.getValue(), "SN-A", SNAPSHOT, null);
		calls.verify(store).saveSmallJob(evaluationId.getValue(), "JOB-new");
	}

	@Test
	void theFirstSubmissionAndTheReevaluationSendTheCompanyTypeTheScreeningRecorded() {
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(store.companyType(BATCH_ID, "A")).thenReturn(Optional.of("CYCLICAL"));
		when(clients.getSnapshot("SN-A")).thenReturn(SNAPSHOT);
		when(store.pinSmall(eq(BATCH_ID), eq("A"), eq("SN-A"), anyString())).thenReturn(new SmallTarget("SN-A", "EV-1", null));
		when(store.smallTarget(BATCH_ID, "A")).thenReturn(new SmallTarget("SN-A", "EV-1", "JOB-1"));
		when(clients.getJob("JOB-1")).thenReturn(ProcessorJob.of(Map.of("status", "FAILED", "error", Map.of("code", "LLM_RESULT_LOST"))));
		when(clients.submitSmall(any(), anyString(), anyString(), anyString(), any(), any())).thenReturn("JOB-1", "JOB-2");

		runner.startSmall(BATCH, "A", "SN-A");
		runner.recoverSmall(BATCH, "A", "EV-1");

		verify(clients, times(2)).submitSmall(eq(BATCH), eq("A"), anyString(), eq("SN-A"), eq(SNAPSHOT), eq("CYCLICAL"));
	}

	@Test
	void aQueuedSmallJobDoesNotQualifyForRecovery() {
		when(store.smallTarget(BATCH_ID, "A")).thenReturn(new SmallTarget("SN-A", "EV-old", "JOB-old"));
		when(clients.getJob("JOB-old")).thenReturn(ProcessorJob.of(Map.of("status", "QUEUED")));

		assertThrows(IllegalStateException.class, () -> runner.recoverSmall(BATCH, "A", "EV-old"));
		verify(clients).getJob("JOB-old");
		verifyNoMoreInteractions(clients);
	}

	@Test
	void reservesANewCurrentSelectionBeforeSubmittingAndSavingItsJob() {
		List<SelectionEntry> entries = List.of(new SelectionEntry("A", null, null, RunStatus.NOT_EVALUATED, null, null));
		Map<String, Object> payload = BATCH.selectionRequest("SEL-new", entries);
		when(clients.submitSelection(payload)).thenReturn("JOB-large");

		assertEquals("JOB-large", runner.submitSelection(BATCH, "SEL-prior", "SEL-new", entries));

		InOrder calls = inOrder(store, clients);
		calls.verify(store).beginSelection(eq(BATCH_ID), eq("SEL-prior"), eq("SEL-new"), eq(payload), any());
		calls.verify(clients).submitSelection(payload);
		calls.verify(store).saveSelectionJob(BATCH_ID, "SEL-new", "JOB-large");
	}

	@Test
	void doesNotSubmitSelectionBuiltFromASupersededSmallAttempt() {
		when(store.smallTarget(BATCH_ID, "A")).thenReturn(new SmallTarget("SN-A", "EV-new", "JOB-new"));
		List<SelectionEntry> stale = List.of(new SelectionEntry("A", "EV-old", "SN-A", RunStatus.COMPLETED,
				null, "missing evidence"));

		assertThrows(IllegalStateException.class, () -> runner.submitSelection(BATCH, "SEL-prior", "SEL-new", stale));
		verifyNoInteractions(clients);
	}

	@Test
	void aSelectionSupersededWhilePollingDoesNotReturnAResult() {
		when(store.selectionJobId(BATCH_ID, "SEL-old")).thenReturn("JOB-old");
		when(clients.getJob("JOB-old")).thenReturn(ProcessorJob.of(Map.of("status", "COMPLETED", "result", Map.of("selectionId", "SEL-old"))));
		doThrow(new IllegalStateException("superseded")).when(store).requireCurrentSelection(BATCH_ID, "SEL-old");

		assertThrows(IllegalStateException.class, () -> runner.currentSelectionJob(BATCH, "SEL-old"));
		InOrder calls = inOrder(store, clients);
		calls.verify(clients).getJob("JOB-old");
		calls.verify(store).requireCurrentSelection(BATCH_ID, "SEL-old");
	}
}
