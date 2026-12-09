package com.buffetttest.data;

import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
class SnapshotController {

	private final JdbcClient jdbc;

	SnapshotController(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	// 본문 JSON을 그대로 돌려준다 (평가 서비스가 Small 요청의 snapshot에 넣는다)
	@GetMapping(value = "/v1/snapshots/{snapshotId}", produces = MediaType.APPLICATION_JSON_VALUE)
	String get(@PathVariable String snapshotId) {
		return jdbc.sql("SELECT body::text FROM snapshot WHERE snapshot_id = ?")
				.param(snapshotId)
				.query(String.class)
				.optional()
				.orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "snapshot not found"));
	}
}
