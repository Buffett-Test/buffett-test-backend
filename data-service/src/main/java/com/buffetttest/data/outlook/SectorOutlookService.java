package com.buffetttest.data.outlook;

import static com.buffetttest.data.JsonDoc.obj;
import static com.buffetttest.data.outlook.Window.KST;
import static com.buffetttest.data.outlook.Window.SECONDS;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

/**
 * 스냅샷 선택 절 sectorOutlook(E19). 내부 전용(Gateway 미노출). 국내 기사는 약관상 AI 입력으로 쓸 수 없어 정부 기록·공시·공식
 * 통계만 쓴다. 응답을 받은 시각을 가용 확인 시각(ARCHIVED_RESPONSE)으로 쓴다. 출처 하나가 실패해도 나머지로 만든다(결정 기록 38·39절)
 */
@Service
public class SectorOutlookService {

	private static final Logger log = LoggerFactory.getLogger(SectorOutlookService.class);

	private final OutlookArchive archive;
	final List<OutlookSource> sources;

	SectorOutlookService(OutlookArchive archive, JsonMapper json, @Value("${sec.user-agent:}") String secAgent, @Value("${eia.key:}") String eiaKey,
			@Value("${ecos.url}") String ecosUrl, @Value("${ecos.key:}") String ecosKey, @Value("${data-go-kr.key:}") String dataKey) {
		this.archive = archive;
		DataPortal portal = new DataPortal(dataKey);
		// 순서가 출처 번호(S1, S2, …)와 같은 날짜 항목의 순서를 정하므로 스냅샷 해시에 들어간다
		this.sources = List.of(new FederalRegister(json), new DefenseNews(), new SecFilings(json, archive, secAgent), new OilPrices(json, eiaKey),
				new BusinessSurvey(json, ecosUrl, ecosKey), new PolicyNews(portal), new CustomsExports(portal, archive));
	}

	/** asOf 예: 2026-12-19T09:00:00+09:00. sector는 32절 섹터(없으면 공통 항목만) */
	public Map<String, Object> outlook(String sector, OffsetDateTime asOf) {
		Window w = new Window(asOf);
		Collected collected = new Collected();
		for (OutlookSource source : sources) {
			source.queries(Sector.of(sector), w).forEach(collected::add);
		}
		return collected.document(sector, w);
	}

	/** 토요일 09:00 마감 전에 받아 두어 가용 확인 시각이 asOf 앞에 오게 한다 */
	@Scheduled(cron = "0 30 8 * * SAT", zone = "Asia/Seoul")
	void warm() {
		OffsetDateTime asOf = OffsetDateTime.of(LocalDate.now(KST), LocalTime.of(9, 0), KST);
		outlook(null, asOf);
		Sector.names().forEach(s -> outlook(s, asOf));
	}

	/** 한 번의 요청에서 모은 출처와 항목 */
	private class Collected {

		private final List<Map<String, Object>> sources = new ArrayList<>();
		private final List<Map<String, Object>> items = new ArrayList<>();

		/** 항목이 하나라도 나온 응답만 출처로 센다 */
		void add(OutlookQuery query) {
			try {
				OutlookArchive.Raw raw = archive.fetch(query.call());
				List<Map<String, Object>> got = query.parse().apply(raw.body());
				if (got.isEmpty()) {
					return;
				}
				String id = "S" + (sources.size() + 1);
				sources.add(obj("sourceId", id, "kind", query.kind(), "versionId", query.kind().toLowerCase() + "-" + sha256(raw.body()).substring(0, 16),
						"url", query.call().publicUrl(), "availability", obj("availableBy", raw.fetchedAt().atZoneSameInstant(KST).format(SECONDS),
								"method", "ARCHIVED_RESPONSE", "recordRef", "records/outlook/" + sha256(query.call().request()).substring(0, 16))));
				got.forEach(it -> it.put("sourceId", id));
				items.addAll(got);
			} catch (RuntimeException ex) {
				// 선택 절이라 출처 하나가 실패해도 나머지로 만든다
				log.warn("업종 동향 {} 실패: {}", query.kind(), ex.getMessage());
			}
		}

		Map<String, Object> document(String sector, Window w) {
			List<Map<String, Object>> list = OutlookItems.merge(items); // 같은 문서가 여러 검색어에 걸리면 하나만
			Map<String, Object> fieldSources = new LinkedHashMap<>();
			LinkedHashSet<String> used = new LinkedHashSet<>();
			for (int i = 0; i < list.size(); i++) {
				String id = (String) list.get(i).remove("sourceId");
				fieldSources.put("/sections/sectorOutlook/items/" + i, List.of(id));
				used.add(id);
			}
			Map<String, Object> section = obj("evidenceId", "E19", "sourceIds", new ArrayList<>(used), "presence", list.isEmpty() ? "NOT_FOUND" : "PRESENT",
					"sector", sector, "period", obj("from", w.from(), "to", w.to()), "items", list);
			return obj("asOf", w.asOf().withOffsetSameInstant(KST).format(SECONDS), "sources",
					sources.stream().filter(s -> used.contains(s.get("sourceId"))).toList(), "fieldSources", fieldSources,
					"sections", Map.of("sectorOutlook", section));
		}
	}

	private static String sha256(String s) {
		try {
			return String.format("%064x", new BigInteger(1, MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
