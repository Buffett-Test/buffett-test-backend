package com.buffetttest.evaluation;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.stereotype.Component;

/**
 * The batches this process is evaluating or recovering right now, so a recovery never runs beside another run of the
 * same batch (backend #50). In memory on purpose: after a restart no run is in progress.
 */
@Component
class BatchRuns {

	enum Kind {
		EVALUATION, RECOVERY
	}

	private final ConcurrentMap<String, Kind> running = new ConcurrentHashMap<>();

	/** Empty when the run may start; otherwise the run already in progress, and nothing starts. */
	Optional<Kind> start(String batchId, Kind kind) {
		return Optional.ofNullable(running.putIfAbsent(batchId, kind));
	}

	void finish(String batchId) {
		running.remove(batchId);
	}

	Optional<Kind> running(String batchId) {
		return Optional.ofNullable(running.get(batchId));
	}
}
