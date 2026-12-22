package com.buffetttest.notification.adminbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.buffetttest.notification.telegram.TelegramClient;
import com.buffetttest.notification.Examples;

/**
 * B08-01·B08-02 against an isolated PostgreSQL schema (same B02_TEST_JDBC_* database as the other DB tests): V3 keeps one
 * row per Telegram update, never changed, so a command is not run again after a restart, and one-time confirmation codes
 * that run a command once. Telegram is a test double.
 */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class AdminBotPostgresTest {

	private static final long CHAT = -1001234L;
	private static final long ADMIN = 111L;
	private static final Instant NOW = Instant.parse("2026-12-21T01:00:00Z");
	private static final OffsetDateTime AT = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

	private Flyway flyway;
	private boolean migrated;
	private JdbcClient jdbc;
	private AdminBotUpdates store;

	@BeforeEach
	void migrateIsolatedSchema() {
		String url = requiredEnvironment("B02_TEST_JDBC_URL");
		if (!url.startsWith("jdbc:postgresql://")) {
			throw new IllegalArgumentException("Tests require an explicit PostgreSQL JDBC URL");
		}
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath()) || target.getRawUserInfo() != null
				|| target.getRawQuery() != null || target.getRawFragment() != null) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = requiredEnvironment("B02_TEST_JDBC_USER");
		String password = requiredEnvironment("B02_TEST_JDBC_PASSWORD");
		String schema = "b08_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
		store = new AdminBotUpdates(jdbc);
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (migrated) {
			flyway.clean();
		}
	}

	@Test
	void migrationsV1ToV6ApplyInOrder() {
		assertEquals(List.of("1", "2", "3", "4", "5", "6"), jdbc.sql(
				"SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank")
				.query(String.class).list());
	}

	@Test
	void anUpdateIsTakenOnceAndTheLastOneIsKnown() {
		assertEquals(OptionalLong.empty(), store.lastUpdateId());

		assertTrue(store.take(7, AdminBotUpdates.Outcome.ACCEPTED, AT));
		assertFalse(store.take(7, AdminBotUpdates.Outcome.IGNORED, AT.plusSeconds(1)));
		assertTrue(store.take(9, AdminBotUpdates.Outcome.STALE, AT));

		assertEquals(OptionalLong.of(9), store.lastUpdateId());
		assertEquals("ACCEPTED", jdbc.sql("SELECT outcome FROM admin_update WHERE update_id = 7").query(String.class).single());
	}

	@Test
	void concurrentTakesOfOneUpdateLetExactlyOneThrough() throws Exception {
		try (var pool = Executors.newFixedThreadPool(8)) {
			List<Future<Boolean>> takes = new java.util.ArrayList<>();
			for (int i = 0; i < 8; i++) {
				takes.add(pool.submit(() -> store.take(42, AdminBotUpdates.Outcome.ACCEPTED, AT)));
			}
			long winners = 0;
			for (Future<Boolean> take : takes) {
				winners += take.get() ? 1 : 0;
			}
			assertEquals(1, winners);
		}
	}

	@Test
	void takenUpdatesCannotBeChangedOrDeleted() {
		store.take(5, AdminBotUpdates.Outcome.ACCEPTED, AT);

		for (String sql : List.of("UPDATE admin_update SET outcome = 'IGNORED' WHERE update_id = 5",
				"DELETE FROM admin_update WHERE update_id = 5", "TRUNCATE admin_update")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(sql).update(), sql);
		}
		assertThrows(DataAccessException.class,
				() -> jdbc.sql("INSERT INTO admin_update VALUES (6, now(), 'RUN')").update());
		assertEquals(OptionalLong.of(5), store.lastUpdateId());
	}

	@Test
	void aRestartedBotDoesNotRunACommandAgainAndResumesAfterIt() {
		TelegramClient telegram = mock(TelegramClient.class);
		when(telegram.configured()).thenReturn(true);
		List<Long> runs = new CopyOnWriteArrayList<>();
		Map<String, Object> status = Map.of("update_id", 70, "message", Map.of("date", NOW.getEpochSecond(),
				"chat", Map.of("id", CHAT), "from", Map.of("id", ADMIN), "text", "/status"));
		// Telegram delivers update 70 again after the restart, as it does until a later offset confirms it.
		when(telegram.getUpdates(any(), any()))
				.thenReturn(new TelegramClient.Updates(List.of(Examples.JSON.valueToTree(status))));

		AdminBotPoller first = poller(telegram, runs);
		assertTrue(first.prepare());
		first.pollOnce();
		AdminBotPoller restarted = poller(telegram, runs);
		assertTrue(restarted.prepare());
		restarted.pollOnce();

		assertEquals(List.of(70L), runs);
		org.mockito.Mockito.verify(telegram).getUpdates(OptionalLong.of(71), Duration.ofSeconds(50));
	}

	// --- one-time confirmation codes (B08-02) ---

	private static final AdminConfirmations.Pending RECOVER = new AdminConfirmations.Pending(
			AdminConfirmations.Command.RECOVER, "2026-12-20", null, false);

	@Test
	void aCodeIsUsedOnceByTheAdminWhoAskedBeforeItExpires() {
		AdminConfirmations codes = new AdminConfirmations(jdbc);
		String code = codes.issue(RECOVER, ADMIN, AT, Duration.ofMinutes(5));
		assertTrue(code.matches("[A-Z2-9]{6}"), code);

		assertEquals(new AdminConfirmations.Refused(AdminConfirmations.Reason.OTHER_USER), codes.use(code, 222L, AT));
		assertEquals(new AdminConfirmations.Refused(AdminConfirmations.Reason.NOT_FOUND), codes.use("ZZZZZZ", ADMIN, AT));
		assertEquals(new AdminConfirmations.Granted(RECOVER), codes.use(code, ADMIN, AT.plusSeconds(10)));
		assertEquals(new AdminConfirmations.Refused(AdminConfirmations.Reason.USED), codes.use(code, ADMIN, AT.plusSeconds(20)));

		String late = codes.issue(new AdminConfirmations.Pending(AdminConfirmations.Command.REVOKE, "RPT-1", "유출", false),
				ADMIN, AT, Duration.ofMinutes(5));
		assertEquals(new AdminConfirmations.Refused(AdminConfirmations.Reason.EXPIRED),
				codes.use(late, ADMIN, AT.plusMinutes(5)));
		String unknown = codes.issue(new AdminConfirmations.Pending(AdminConfirmations.Command.RESEND, "SEL-U", null, true),
				ADMIN, AT, Duration.ofMinutes(5));
		assertEquals(new AdminConfirmations.Granted(new AdminConfirmations.Pending(AdminConfirmations.Command.RESEND,
				"SEL-U", null, true)), codes.use(unknown, ADMIN, AT.plusMinutes(4)));
	}

	@Test
	void theManualRunCommandsKeepTheirSundayUntilConfirmed() {
		// V4 (backend #57): /evaluate and /publish hold a code like the other three; no other command is accepted.
		AdminConfirmations codes = new AdminConfirmations(jdbc);
		for (AdminConfirmations.Command command : List.of(AdminConfirmations.Command.EVALUATE,
				AdminConfirmations.Command.PUBLISH)) {
			var pending = new AdminConfirmations.Pending(command, "2026-12-20", null, false);
			String code = codes.issue(pending, ADMIN, AT, Duration.ofMinutes(5));
			assertEquals(new AdminConfirmations.Granted(pending), codes.use(code, ADMIN, AT.plusSeconds(10)));
			assertEquals(new AdminConfirmations.Refused(AdminConfirmations.Reason.USED), codes.use(code, ADMIN, AT.plusSeconds(20)));
		}
		assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.sql("""
				INSERT INTO admin_confirmation (code, command, target, requested_by, requested_at, expires_at)
				VALUES ('ZZZZZZ', 'DELETE', '2026-12-20', 1, now(), now() + interval '5 minutes')""").update());
	}

	@Test
	void aQuoteCodeKeepsTheWholePostUntilConfirmed() {
		AdminConfirmations codes = new AdminConfirmations(jdbc);
		var pending = new AdminConfirmations.Pending(AdminConfirmations.Command.QUOTE,
				"오늘의 투자 한마디\n\n" + "가".repeat(500) + "\n원문: https://example.invalid/a", null, false);
		String code = codes.issue(pending, ADMIN, AT, Duration.ofMinutes(5));
		assertEquals(new AdminConfirmations.Granted(pending), codes.use(code, ADMIN, AT.plusSeconds(10)));
	}

	@Test
	void concurrentConfirmsOfOneCodeGrantItOnce() throws Exception {
		AdminConfirmations codes = new AdminConfirmations(jdbc);
		String code = codes.issue(RECOVER, ADMIN, AT, Duration.ofMinutes(5));
		try (var pool = Executors.newFixedThreadPool(8)) {
			List<Future<AdminConfirmations.Use>> uses = new java.util.ArrayList<>();
			for (int i = 0; i < 8; i++) {
				uses.add(pool.submit(() -> codes.use(code, ADMIN, AT.plusSeconds(1))));
			}
			long granted = 0;
			for (Future<AdminConfirmations.Use> use : uses) {
				granted += use.get() instanceof AdminConfirmations.Granted ? 1 : 0;
			}
			assertEquals(1, granted);
		}
	}

	@Test
	void aCodeCannotBeRewrittenReusedOrDeleted() {
		AdminConfirmations codes = new AdminConfirmations(jdbc);
		String code = codes.issue(RECOVER, ADMIN, AT, Duration.ofMinutes(5));
		String other = codes.issue(RECOVER, ADMIN, AT, Duration.ofMinutes(5));
		codes.use(code, ADMIN, AT.plusSeconds(1));

		for (String sql : List.of(
				"UPDATE admin_confirmation SET used_at = NULL WHERE code = '" + code + "'",
				"UPDATE admin_confirmation SET used_at = now() WHERE code = '" + code + "'",
				"UPDATE admin_confirmation SET target = '2026-12-13' WHERE code = '" + other + "'",
				"UPDATE admin_confirmation SET expires_at = expires_at + interval '1 day' WHERE code = '" + other + "'",
				"DELETE FROM admin_confirmation WHERE code = '" + other + "'",
				"TRUNCATE admin_confirmation",
				"INSERT INTO admin_confirmation (code, command, target, requested_by, requested_at, expires_at) "
						+ "VALUES ('ABCDEF', 'REVOKE', 'RPT-1', 1, now(), now() + interval '5 minutes')",
				"INSERT INTO admin_confirmation (code, command, target, confirmed_not_posted, requested_by, requested_at, expires_at) "
						+ "VALUES ('ABCDEG', 'RECOVER', '2026-12-20', true, 1, now(), now() + interval '5 minutes')",
				"INSERT INTO admin_confirmation (code, command, target, requested_by, requested_at, expires_at) "
						+ "VALUES ('abc', 'RECOVER', '2026-12-20', 1, now(), now() + interval '5 minutes')")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(sql).update(), sql);
		}
		assertEquals(new AdminConfirmations.Granted(RECOVER), codes.use(other, ADMIN, AT.plusSeconds(2)));
	}

	private AdminBotPoller poller(TelegramClient telegram, List<Long> runs) {
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		beans.addBean("commands", (AdminCommands) message -> runs.add(message.updateId()));
		// A new store object on the same schema, as after a restart.
		return new AdminBotPoller(telegram, new AdminBotUpdates(jdbc), beans.getBeanProvider(AdminCommands.class), true,
				String.valueOf(CHAT), Duration.ofSeconds(50), Duration.ofMinutes(5),
				new AdminBotPoller.Backoff(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(5)),
				Clock.fixed(NOW, ZoneOffset.UTC), duration -> { });
	}

	private static String requiredEnvironment(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(name + " is required");
		}
		return value;
	}
}
