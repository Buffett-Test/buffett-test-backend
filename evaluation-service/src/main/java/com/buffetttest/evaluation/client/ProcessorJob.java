package com.buffetttest.evaluation.client;

import java.util.Map;

/**
 * A processor job as {@code GET /v1/jobs/{id}} answers it (EvaluationEngine API §1): its state, and the result of a
 * completed job or the error of a failed one. The result and error stay JSON documents; only the state is read here.
 */
public record ProcessorJob(String jobId, Status status, Map<String, Object> result, Map<String, Object> error) {

	public enum Status { QUEUED, RUNNING, COMPLETED, FAILED }

	/** The body as the processor sent it, checked: a known status, a result when completed, an error when failed. */
	@SuppressWarnings("unchecked")
	public static ProcessorJob of(Map<String, Object> body) {
		if (body == null || !(body.get("status") instanceof String status)) {
			throw new IllegalStateException("Processor did not return the job status");
		}
		Status state;
		try {
			state = Status.valueOf(status);
		} catch (IllegalArgumentException ex) {
			throw new IllegalStateException("Processor returned an unknown job status");
		}
		Object result = body.get("result");
		Object error = body.get("error");
		if (state == Status.COMPLETED && !(result instanceof Map<?, ?>)) {
			throw new IllegalStateException("Processor job is missing its result");
		}
		if (state == Status.FAILED && !(error instanceof Map<?, ?>)) {
			throw new IllegalStateException("Processor job is missing its error");
		}
		return new ProcessorJob((String) body.get("jobId"), state,
				state == Status.COMPLETED ? (Map<String, Object>) result : null,
				state == Status.FAILED ? (Map<String, Object>) error : null);
	}

	public boolean finished() {
		return status == Status.COMPLETED || status == Status.FAILED;
	}

	public boolean completed() {
		return status == Status.COMPLETED;
	}

	public boolean failed() {
		return status == Status.FAILED;
	}

	/** {@code INPUT_INVALID} fails the same way on the same input; the other worker errors may pass on a new attempt. */
	public boolean mayPassOnRetry() {
		return !failed() || mayPassOnRetry(error);
	}

	/** The same rule for the error of a failure already recorded. */
	public static boolean mayPassOnRetry(Map<String, Object> error) {
		return error == null || !"INPUT_INVALID".equals(error.get("code"));
	}
}
