package com.buffetttest.data.outlook;

import java.net.URI;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** 받은 응답 원본의 보관소(outlook_raw). 같은 요청은 다시 부르지 않는다 */
@Repository
class OutlookArchive {

	record Raw(String body, OffsetDateTime fetchedAt) {}

	private final JdbcClient jdbc;
	private final RestClient http = RestClient.create();

	OutlookArchive(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	Raw fetch(OutlookCall call) {
		return jdbc.sql("SELECT body, fetched_at FROM outlook_raw WHERE request = ?").param(call.request())
				.query((rs, i) -> new Raw(rs.getString(1), rs.getObject(2, OffsetDateTime.class))).optional().orElseGet(() -> save(call));
	}

	private Raw save(OutlookCall call) {
		String body = get(call);
		call.check().accept(body);
		try {
			Thread.sleep(150); // 연속 호출 간격(SEC는 초당 10회 이하)
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return jdbc.sql("INSERT INTO outlook_raw (request, body) VALUES (?, ?) ON CONFLICT (request) DO UPDATE SET request = EXCLUDED.request RETURNING body, fetched_at")
				.params(call.request(), body).query((rs, i) -> new Raw(rs.getString(1), rs.getObject(2, OffsetDateTime.class))).single();
	}

	String get(OutlookCall call) {
		try {
			return http.get().uri(URI.create(call.url())).headers(h -> call.headers().forEach(h::set)).retrieve().body(String.class);
		} catch (ResourceAccessException ex) {
			// 원래 메시지에는 주소가 들어 있고 ECOS는 주소 경로에 키가 있다. 로그에 남지 않게 요청 기록으로 바꾼다
			throw new IllegalStateException("연결 실패 " + call.request());
		}
	}
}
