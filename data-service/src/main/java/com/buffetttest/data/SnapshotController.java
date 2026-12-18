package com.buffetttest.data;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.dart.ElementsController;
import com.buffetttest.data.dart.ValuationController;
import com.buffetttest.data.ecos.MacroController;
import com.buffetttest.data.krx.RelativeChartController;
import com.buffetttest.data.outlook.SectorOutlookController;

import tools.jackson.databind.json.JsonMapper;

@RestController
class SnapshotController {

	private static final ZoneOffset KST = ZoneOffset.ofHours(9);
	private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final ElementsController elements;
	private final ValuationController valuation;
	private final MacroController macro;
	private final SectorOutlookController outlook;
	private final RelativeChartController sectors;

	SnapshotController(JdbcClient jdbc, JsonMapper json, ElementsController elements, ValuationController valuation, MacroController macro,
			SectorOutlookController outlook, RelativeChartController sectors) {
		this.jdbc = jdbc;
		this.json = json;
		this.elements = elements;
		this.valuation = valuation;
		this.macro = macro;
		this.outlook = outlook;
		this.sectors = sectors;
	}

	record Create(List<String> companyIds, OffsetDateTime asOf, LocalDate priceDate) {}

	/**
	 * 기업별 스냅샷 생성. 같은 기업·마감(asOf)에 이미 있으면 기존 ID (스냅샷 스키마 4·5절).
	 * 수집 전이거나 시세가 없는 기업은 failed에 사유와 함께 남긴다
	 */
	@PostMapping("/v1/snapshots")
	Map<String, Object> create(@RequestBody Create req) throws InterruptedException {
		if (req.companyIds() == null || req.companyIds().isEmpty() || req.asOf() == null || req.priceDate() == null) {
			throw new ResponseStatusException(BAD_REQUEST, "companyIds, asOf, priceDate 필요");
		}
		// 같은 시각을 다른 오프셋으로 보내도 본문·ID가 같도록 KST로 맞춘다
		OffsetDateTime asOf = req.asOf().withOffsetSameInstant(KST);
		String priceDate = req.priceDate().format(DateTimeFormatter.BASIC_ISO_DATE);
		// 공시는 접수일 다음 날 00:00에 가용했다고 보므로 마감 전날까지 접수된 보고서 (/v1/valuation과 같은 기준)
		String baseDate = asOf.toLocalDate().minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
		Map<String, Object> macroPart = null;
		Map<String, Map<String, Object>> outlookBySector = new HashMap<>();
		List<Map<String, Object>> snapshots = new ArrayList<>(), failed = new ArrayList<>();
		for (String company : req.companyIds()) {
			String existing = find(company, asOf);
			if (existing != null) {
				snapshots.add(obj("companyId", company, "snapshotId", existing, "created", false));
				continue;
			}
			try {
				Map<String, Object> e = elements.elements(company, baseDate);
				Map<String, Object> v = valuation.valuation(company, priceDate, asOf);
				if (macroPart == null) {
					macroPart = macroOrNull(asOf);
				}
				String sector = sectors.sectorOf(company);
				Map<String, Object> outlookPart = outlookBySector.computeIfAbsent(String.valueOf(sector), k -> outlookOrNull(sector, asOf));
				Map<String, Object> body = Snapshots.assemble(e, v, Arrays.asList(macroPart, outlookPart), ReportSummarizer.EXCERPTS,
						OffsetDateTime.now(KST).format(SECONDS));
				int inserted = jdbc.sql("""
						INSERT INTO snapshot (snapshot_id, company_id, as_of, price_date, schema_version, body)
						VALUES (?, ?, ?, ?, ?, ?::jsonb) ON CONFLICT (company_id, as_of) DO NOTHING""")
						.params(body.get("snapshotId"), company, asOf, LocalDate.parse((String) body.get("priceDate")),
								Snapshots.SCHEMA_VERSION, json.writeValueAsString(body))
						.update();
				snapshots.add(obj("companyId", company, "snapshotId", inserted == 1 ? body.get("snapshotId") : find(company, asOf),
						"created", inserted == 1));
			} catch (ResponseStatusException ex) {
				failed.add(obj("companyId", company, "reason", ex.getReason()));
			}
		}
		return obj("asOf", asOf.format(SECONDS), "snapshots", snapshots, "failed", failed);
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

	private String find(String company, OffsetDateTime asOf) {
		return jdbc.sql("SELECT snapshot_id FROM snapshot WHERE company_id = ? AND as_of = ?").params(company, asOf)
				.query(String.class).optional().orElse(null);
	}

	/** 거시 지표는 선택 절이라 ECOS 오류여도 스냅샷은 만든다 */
	private Map<String, Object> macroOrNull(OffsetDateTime asOf) throws InterruptedException {
		try {
			return macro.macro(asOf);
		} catch (ResponseStatusException ex) {
			return Map.of("sections", Map.of("macroIndicators", Map.of("presence", "NOT_FOUND")));
		}
	}

	/** 업종 동향도 선택 절이라 실패해도 스냅샷은 만든다 */
	private Map<String, Object> outlookOrNull(String sector, OffsetDateTime asOf) {
		try {
			return outlook.outlook(sector, asOf);
		} catch (RuntimeException ex) {
			return null;
		}
	}

	private static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}
}
