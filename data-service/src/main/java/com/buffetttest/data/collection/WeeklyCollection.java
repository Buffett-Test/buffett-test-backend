package com.buffetttest.data.collection;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import com.buffetttest.data.Week;
import com.buffetttest.data.company.PublicCompanyService;
import com.buffetttest.data.constituent.ConstituentService;
import com.buffetttest.data.dart.DartService;
import com.buffetttest.data.ecos.MacroService;
import com.buffetttest.data.krx.Krx;


/**
 * 토요일 09:00 KST 주간 수집(결정 기록 15·16·19절): KRX 5년 시세 채우기, ECOS 거시 지표,
 * 현재 구성종목 전체의 정기보고서 감지·수집, KRX 시세에서 사라진 구성종목 표시, 공개 목록용 재무 비율. 새 보고서 판정은 collect가 접수번호로 한다
 */
// ponytail: /admin 인증 없음 (A07 전까지 로컬 전용)
@RestController
class WeeklyCollection {

	private static final Logger log = LoggerFactory.getLogger(WeeklyCollection.class);
	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private final JdbcClient jdbc;
	private final Krx krx;
	private final MacroService macro;
	private final DartService dart;
	private final ConstituentService constituents;
	private final PublicCompanyService publicCompanies;

	WeeklyCollection(JdbcClient jdbc, Krx krx, MacroService macro, DartService dart,
			ConstituentService constituents, PublicCompanyService publicCompanies) {
		this.jdbc = jdbc;
		this.krx = krx;
		this.macro = macro;
		this.dart = dart;
		this.constituents = constituents;
		this.publicCompanies = publicCompanies;
	}

	@Scheduled(cron = "0 0 9 * * SAT", zone = "Asia/Seoul")
	void scheduled() throws InterruptedException {
		log.info("주간 수집 결과: {}", run());
	}

	/** 수동 실행. 지금 시각 기준 가장 최근 토요일 09:00 배치를 다시 채운다(이미 받은 것은 건너뜀) */
	@PostMapping("/admin/weekly/run")
	synchronized Map<String, Object> run() throws InterruptedException {
		long start = System.nanoTime();
		Week w = Week.of(ZonedDateTime.now(Week.KST));
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("asOf", w.asOf().toString());

		String priceDate = krx.tradingDay(w.priceDate());
		LocalDate trade = LocalDate.parse(priceDate, YMD);
		out.put("priceDate", priceDate);
		out.put("krxCalls", krx.backfill(trade.minusYears(5).minusDays(10), trade));

		out.put("missing", constituents.checkListing(priceDate).get("missing"));

		macro.macro(w.asOf());

		List<String> codes = jdbc.sql("SELECT DISTINCT stock_code FROM constituent WHERE end_date IS NULL ORDER BY 1")
				.query(String.class).list();
		List<Map<String, String>> failed = new ArrayList<>();
		int dartCalls = 0;
		for (String code : codes) {
			try {
				dartCalls += (int) dart.collect(code, w.baseDate()).get("dartCalls");
			} catch (RuntimeException e) {
				failed.add(Map.of("stockCode", code, "reason", String.valueOf(e.getMessage())));
			}
		}
		out.put("companies", codes.size());
		out.put("dartCalls", dartCalls);
		out.put("failed", failed);
		out.put("publicRatios", publicCompanies.refreshRatios().get("saved"));
		out.put("seconds", (System.nanoTime() - start) / 1_000_000_000);
		return out;
	}
}
