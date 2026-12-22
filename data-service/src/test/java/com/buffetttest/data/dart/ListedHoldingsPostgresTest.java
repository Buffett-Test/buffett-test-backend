package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.krx.Krx;

import tools.jackson.databind.json.JsonMapper;

/** ⑮ 상장 보유지분: 보고서 고르기, 상장사 찾기, 상장주식수 받아 두기. 임시 테이블만 쓴다 */
@EnabledIfEnvironmentVariable(named = "DATA_TEST_JDBC_URL", matches = ".+")
class ListedHoldingsPostgresTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final String BASE = "20261218";
	private static final Map<String, Object> CHILD = item();

	private final DartClient dart = mock(DartClient.class);
	private final Krx krx = mock(Krx.class);
	private SingleConnectionDataSource db;
	private JdbcClient jdbc;

	@BeforeEach
	void setUp() {
		db = new SingleConnectionDataSource(System.getenv("DATA_TEST_JDBC_URL"), System.getenv("DATA_TEST_DB_USER"),
				System.getenv("DATA_TEST_DB_PASSWORD"), true);
		jdbc = JdbcClient.create(db);
		jdbc.sql("CREATE TEMP TABLE dart_corp (corp_code TEXT, stock_code TEXT, corp_name TEXT)").update();
		jdbc.sql("CREATE TEMP TABLE dart_report (rcept_no TEXT, corp_code TEXT, report_nm TEXT, rcept_dt TEXT, fs_div TEXT)").update();
		jdbc.sql("CREATE TEMP TABLE krx_daily (bas_dd TEXT, isu_cd TEXT, list_shrs BIGINT)").update();
		jdbc.sql("INSERT INTO dart_corp VALUES ('P', '000001', '모회사'), ('C', '000002', '자회사'), ('U', '000003', '상장폐지사')").update();
		jdbc.sql("""
				INSERT INTO dart_report VALUES
				('20260310000001', 'P', '사업보고서 (2025.12)', '20260310', 'CFS'),
				('20260814000001', 'P', '반기보고서 (2026.06)', '20260814', 'CFS'),
				('20261113000001', 'P', '분기보고서 (2026.09)', '20261113', 'CFS')""").update();
		when(dart.get(anyString(), any(), anyBoolean())).thenReturn(JSON.readTree("{\"status\":\"013\"}"));
		when(dart.periodic(any(), any(), any())).thenCallRealMethod();
		stakes("20260814000001");
	}

	@AfterEach
	void close() {
		db.destroy();
	}

	@Test
	void 최신_반기보고서의_상장사만_수량_기준일과_함께_준다() {
		price("20260630", 1000);
		price("20260701", 9999); // 기준일 뒤 주식수는 쓰지 않는다

		assertEquals(new ListedHoldingsService.Holdings("2026-06-30", List.of(CHILD)), holdings().of("P", BASE));
		verify(krx, never()).day(any(), any());
	}

	@Test
	void 정기보고서가_없으면_null() {
		assertNull(holdings().of("없음", BASE));
	}

	@Test
	void 기준일_뒤_정정본이면_목록을_비운다() {
		price("20260630", 1000);
		stakes("20261219000001");

		assertEquals(new ListedHoldingsService.Holdings("2026-06-30", List.of()), holdings().of("P", BASE));
	}

	@Test
	void 상장주식수가_없으면_휴장일을_건너뛰고_직전_거래일을_받는다() {
		price("20260620", 5); // 열흘보다 오래된 주식수는 새로 받는다
		when(krx.day(any(), eq("20260630"))).thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "휴장일"));
		when(krx.day(any(), eq("20260629"))).thenAnswer(call -> {
			if (call.getArgument(0).equals("KOSPI")) {
				price("20260629", 1000);
			}
			return List.of();
		});

		assertEquals(List.of(CHILD), holdings().of("P", BASE).items());
		verify(krx).day("KOSPI", "20260629");
		verify(krx).day("KOSDAQ", "20260629");
		verify(krx, never()).day(any(), eq("20260628"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void 스냅샷_15절도_같은_목록을_쓰고_절_순서를_지킨다() throws Exception {
		price("20260630", 1000);
		when(dart.document(any())).thenAnswer(call -> zip(call.getArgument(0)));

		Map<String, Object> document = elements().elements("000001", BASE);
		Map<String, Object> sections = (Map<String, Object>) document.get("sections");
		Map<String, Object> holdings = (Map<String, Object>) sections.get("listedHoldings");
		assertEquals(List.of("coreFinancials", "shareholderReturns", "audit", "governance", "listedHoldings"), List.copyOf(sections.keySet()));
		assertEquals("PRESENT", holdings.get("presence"));
		assertEquals(List.of("S3"), holdings.get("sourceIds"));
		assertEquals(List.of(CHILD), holdings.get("items"));
		assertEquals(List.of(), document.get("issues"));

		stakes("20261219000001");
		document = elements().elements("000001", BASE);
		holdings = (Map<String, Object>) ((Map<String, Object>) document.get("sections")).get("listedHoldings");
		assertEquals("NOT_FOUND", holdings.get("presence"));
		assertEquals(List.of("otrCprInvstmntSttus 2026.06"),
				((List<Map<String, Object>>) document.get("issues")).stream().map(i -> i.get("data")).toList(), "뺀 정정본을 남긴다");
	}

	@Test
	void 공개_영역용에는_15절을_만들지_않고_KRX도_부르지_않는다() {
		assertEquals(false, ((Map<?, ?>) elements().elements("000001", BASE, false).get("sections")).containsKey("listedHoldings"));
		verify(krx, never()).day(any(), any());
	}

	private ListedHoldingsService holdings() {
		return new ListedHoldingsService(jdbc, dart, krx);
	}

	private ElementsService elements() {
		return new ElementsService(jdbc, dart, holdings());
	}

	private void price(String day, long shares) {
		jdbc.sql("INSERT INTO krx_daily VALUES (?, '000002', ?)").params(day, shares).update();
	}

	/** 2026 반기보고서의 타법인 출자 현황. 상장사, 주식수가 없는 회사, 비상장사 */
	private void stakes(String rceptNo) {
		when(dart.get(eq("otrCprInvstmntSttus"), argThat(p -> p != null && "P".equals(p.get("corp_code"))
				&& "2026".equals(p.get("bsns_year")) && "11012".equals(p.get("reprt_code"))), eq(true))).thenReturn(JSON.readTree("""
				{"status":"000","list":[
				{"rcept_no":"%1$s","inv_prm":"㈜자회사","invstmnt_purps":"경영참여","trmend_blce_qy":"300","trmend_blce_qota_rt":"30.0","trmend_blce_acntbk_amount":"500"},
				{"rcept_no":"%1$s","inv_prm":"상장폐지사","invstmnt_purps":"경영참여","trmend_blce_qy":"1","trmend_blce_qota_rt":"1.0","trmend_blce_acntbk_amount":"9"},
				{"rcept_no":"%1$s","inv_prm":"비상장사","invstmnt_purps":"경영참여","trmend_blce_qy":"1","trmend_blce_qota_rt":"1.0","trmend_blce_acntbk_amount":"9"}]}"""
				.formatted(rceptNo)));
	}

	private static Map<String, Object> item() {
		return com.buffetttest.data.JsonDoc.obj("name", "㈜자회사", "stockCode", "000002", "shares", 300L, "sharesReported", 300L,
				"ownership", DartValues.pct("30.0"), "purpose", "경영참여", "bookValue", 500L, "marketValue", null);
	}

	private static byte[] zip(String rceptNo) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(out)) {
			zip.putNextEntry(new ZipEntry(rceptNo + ".xml"));
			zip.write("<DOCUMENT></DOCUMENT>".getBytes());
		}
		return out.toByteArray();
	}
}
