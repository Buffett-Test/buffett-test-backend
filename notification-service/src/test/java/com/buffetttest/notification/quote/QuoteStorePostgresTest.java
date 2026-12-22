package com.buffetttest.notification.quote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V5 against an isolated PostgreSQL schema (same B02_TEST_JDBC_* database as the publication tests). */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class QuoteStorePostgresTest {

	private Flyway flyway;
	private JdbcClient jdbc;
	private QuoteStore store;

	@BeforeEach
	void migrateIsolatedSchema() {
		String url = System.getenv("B02_TEST_JDBC_URL");
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath()) || target.getRawQuery() != null) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = System.getenv("B02_TEST_JDBC_USER");
		String password = System.getenv("B02_TEST_JDBC_PASSWORD");
		String schema = "quote_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
		store = new QuoteStore(jdbc);
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (flyway != null) {
			flyway.clean();
		}
	}

	@Test
	void theMigrationHoldsOneHundredCandidatesOfWhichOnlyTheChosenOneIsSent() {
		assertEquals(100, count("true"));
		assertEquals(90, count("source_checked"));
		assertEquals(100, jdbc.sql("SELECT count(DISTINCT gist) FROM daily_quote").query(Integer.class).single());
		// A summary is never sent as if it were the author's words.
		assertEquals(List.of(new Quote("썰물이 빠져야 누가 벌거벗고 헤엄치고 있었는지 알 수 있다.", "워런 버핏",
				"버크셔 해서웨이 주주서한(2001)")), store.ready());
	}

	@Test
	void aCandidateIsSentOnceItsTextIsFilledInAndTheOrderFollowsTheId() {
		fill(2, "둘째 문장");
		fill(1, "첫 문장");
		assertEquals(List.of("첫 문장", "둘째 문장"), store.ready().stream().map(Quote::text).limit(2).toList());
		assertEquals(3, store.ready().size());
	}

	@Test
	void aTextNeedsACheckedSourceAndMustBeCleanAndUnique() {
		int unchecked = jdbc.sql("SELECT min(id) FROM daily_quote WHERE NOT source_checked").query(Integer.class).single();
		assertThrows(DataIntegrityViolationException.class, () -> fill(unchecked, "확인하지 않은 문장"));
		assertThrows(DataIntegrityViolationException.class, () -> fill(1, " "));
		assertThrows(DataIntegrityViolationException.class, () -> fill(1, "끝에 빈칸 "));
		assertThrows(DataIntegrityViolationException.class, () -> fill(1, "가".repeat(501)));
		fill(1, "같은 문장");
		assertThrows(DataIntegrityViolationException.class, () -> fill(2, "같은 문장"));
	}

	private void fill(int id, String text) {
		jdbc.sql("UPDATE daily_quote SET text = :text WHERE id = :id").param("text", text).param("id", id).update();
	}

	private int count(String condition) {
		return jdbc.sql("SELECT count(*) FROM daily_quote WHERE " + condition).query(Integer.class).single();
	}
}
