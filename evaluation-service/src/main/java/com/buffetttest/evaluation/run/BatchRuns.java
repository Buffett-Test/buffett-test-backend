package com.buffetttest.evaluation.run;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.stereotype.Component;

/**
 * The batches this process is evaluating or recovering right now, so a recovery never runs beside another run of the
 * same batch (backend #50). In memory on purpose: after a restart no run is in progress.
 */
@Component
public class BatchRuns {

	public enum Kind {
		EVALUATION, RECOVERY
	}

	private final ConcurrentMap<String, Kind> running = new ConcurrentHashMap<>();

	/** Empty when the run may start; otherwise the run already in progress, and nothing starts. */
	public Optional<Kind> start(String batchId, Kind kind) {
		return Optional.ofNullable(running.putIfAbsent(batchId, kind));
	}

	public void finish(String batchId) {
		running.remove(batchId);
	}

	public Optional<Kind> running(String batchId) {
		return Optional.ofNullable(running.get(batchId));
	}
}
