package com.buffetttest.notification.publication;

import static com.buffetttest.notification.Examples.JSON;
import static com.buffetttest.notification.Examples.example;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.buffetttest.notification.RequestRejected;
import com.buffetttest.notification.alert.AdminAlerts;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * Backend #50: an admin resend of a channel post. FAILED is sent again; UNKNOWN only once the admin confirmed it is not
 * on the channel; POSTED never. The original record stays and each resend is a new record, judged once.
 */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class PublicationResendPostgresTest {

	private static final String CHANNEL = "-100channel";
	private static final String ADMIN = "-100admin";
	private static final String SELECTION = "SEL-2026W51-FULL";

	private Flyway flyway;
	private boolean migrated;
	private JdbcClient jdbc;
	private PublicationStore store;
	private final TelegramClient telegram = mock(TelegramClient.class);
	private final PublicationServicePostgresTest.MutableClock clock =
			new PublicationServicePostgresTest.MutableClock(Instant.parse("2026-12-21T00:00:03Z"));
	private PublicationService publications;
	private PublicationResends resends;

	@BeforeEach
	void migrateIsolatedSchema() {
		String url = System.getenv("B02_TEST_JDBC_URL");
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!url.startsWith("jdbc:postgresql://") || !"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath())) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = System.getenv("B02_TEST_JDBC_USER");
		String password = System.getenv("B02_TEST_JDBC_PASSWORD");
		String schema = "b50_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema)
				.cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
		store = new PublicationStore(jdbc, JSON);
		when(telegram.configured()).thenReturn(true);
		when(telegram.send(eq(ADMIN), anyString())).thenReturn(new TelegramClient.Posted(1));
		var alerts = new AdminAlerts(telegram, ADMIN, clock);
		publications = new PublicationService(store, telegram, alerts, CHANNEL, clock);
		resends = new PublicationResends(store, telegram, alerts, publications, CHANNEL, clock);
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (migrated) {
			flyway.clean();
		}
	}

	@Test
	void aFailedPostIsSentAgainAsANewRecordAndTheStatusFollowsIt() {
		firstPost(new TelegramClient.Rejected(403));
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(77));
		clearInvocations(telegram);

		var result = resends.resend(SELECTION, false);

		assertEquals(new PublicationResends.Result(SELECTION, 1, "POSTED", null), result);
		String message = jdbc.sql("SELECT message FROM publication").query(String.class).single();
		verify(telegram).send(CHANNEL, message);
		var status = publications.status(SELECTION).orElseThrow();
		assertEquals("POSTED", status.status());
		assertEquals(1, status.resends());
		assertEquals(null, status.error());
		assertEquals("FAILED", jdbc.sql("SELECT status FROM publication").query(String.class).single(),
				"the original record stays as it was");
		assertEquals(77L, jdbc.sql("SELECT message_id FROM publication_resend").query(Long.class).single());
	}

	@Test
	void aPostOnTheChannelIsNeverSentAgain() {
		firstPost(new TelegramClient.Posted(5));

		assertRejected("ALREADY_POSTED", 409, () -> resends.resend(SELECTION, true));

		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
	}

	@Test
	void anUnknownPostIsSentAgainOnlyAfterTheAdminConfirmedItIsNotOnTheChannel() {
		firstPost(new TelegramClient.Lost("timeout"));

		assertRejected("CONFIRMATION_REQUIRED", 409, () -> resends.resend(SELECTION, false));
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());

		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(9));
		assertEquals("POSTED", resends.resend(SELECTION, true).status());
		assertTrue(jdbc.sql("SELECT confirmed_not_posted FROM publication_resend").query(Boolean.class).single());
		assertRejected("ALREADY_POSTED", 409, () -> resends.resend(SELECTION, true));
	}

	@Test
	void aPostNotYetJudgedOrUnknownToTheServiceIsRefused() {
		assertRejected("PUBLICATION_NOT_FOUND", 404, () -> resends.resend("SEL-NONE", false));
		publications.accept(example("notification-publish-request"));

		assertRejected("PUBLICATION_IN_PROGRESS", 409, () -> resends.resend(SELECTION, false));
		verify(telegram, never()).send(eq(CHANNEL), anyString());
	}

	@Test
	void aResendIsOneCallJudgedLikeTheFirstPostWithoutRetriesAndFailuresReachTheAdmin() {
		firstPost(new TelegramClient.Rejected(400));
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Retry(Duration.ZERO),
				new TelegramClient.Rejected(403), new TelegramClient.Lost("cut"));
		clearInvocations(telegram);

		assertEquals(new PublicationResends.Result(SELECTION, 1, "FAILED", "TELEGRAM_UNAVAILABLE"),
				resends.resend(SELECTION, false));
		assertEquals(new PublicationResends.Result(SELECTION, 2, "FAILED", "TELEGRAM_REJECTED"),
				resends.resend(SELECTION, false));
		assertEquals(new PublicationResends.Result(SELECTION, 3, "UNKNOWN", "TELEGRAM_RESPONSE_LOST"),
				resends.resend(SELECTION, false));
		assertRejected("CONFIRMATION_REQUIRED", 409, () -> resends.resend(SELECTION, false));

		verify(telegram, times(3)).send(eq(CHANNEL), anyString());
		ArgumentCaptor<String> alerts = ArgumentCaptor.forClass(String.class);
		verify(telegram, times(3)).send(eq(ADMIN), alerts.capture());
		assertTrue(alerts.getAllValues().getLast().contains("TELEGRAM_UNKNOWN"));
		var status = publications.status(SELECTION).orElseThrow();
		assertEquals("UNKNOWN", status.status());
		assertEquals("TELEGRAM_RESPONSE_LOST", status.error().code());
		assertEquals(3, status.resends());
	}

	@Test
	void withoutTelegramSettingsNothingIsRecordedOrSent() {
		firstPost(new TelegramClient.Rejected(403));
		when(telegram.configured()).thenReturn(false);

		assertRejected("TELEGRAM_NOT_CONFIGURED", 503, () -> resends.resend(SELECTION, false));
		assertEquals(0, jdbc.sql("SELECT count(*) FROM publication_resend").query(Integer.class).single());
	}

	@Test
	void aResendBeingSentReadsAsAPostInProgressAndBlocksAnother() {
		firstPost(new TelegramClient.Rejected(403));
		jdbc.sql("""
				INSERT INTO publication_resend (selection_id, resend_no, confirmed_not_posted, requested_at, status)
				VALUES (:s, 1, false, now(), 'SENDING')""").param("s", SELECTION).update();

		var status = publications.status(SELECTION).orElseThrow();

		assertEquals("ACCEPTED", status.status());
		assertEquals(null, status.error(), "the first post's failure is no longer the state");
		assertRejected("PUBLICATION_IN_PROGRESS", 409, () -> resends.resend(SELECTION, false));
	}

	@Test
	void aResendLeftSendingByARestartBecomesUnknownAndIsNeverRewrittenOrDeleted() {
		firstPost(new TelegramClient.Rejected(403));
		// The process stopped after recording the resend, before Telegram answered.
		jdbc.sql("""
				INSERT INTO publication_resend (selection_id, resend_no, confirmed_not_posted, requested_at, status)
				VALUES (:s, 1, false, now(), 'SENDING')""").param("s", SELECTION).update();
		var restarted = new PublicationService(store, telegram, new AdminAlerts(telegram, ADMIN, clock), CHANNEL, clock);

		restarted.recoverInterrupted();

		assertEquals("UNKNOWN", restarted.status(SELECTION).orElseThrow().status());
		assertThrows(DataAccessException.class, () -> jdbc.sql("UPDATE publication_resend SET status = 'POSTED', "
				+ "posted_at = now(), message_id = 1, error_code = NULL").update());
		assertThrows(DataAccessException.class, () -> jdbc.sql("DELETE FROM publication_resend").update());
	}

	private void firstPost(TelegramClient.Result result) {
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(result);
		publications.accept(example("notification-publish-request"));
		publications.deliverDue();
		org.junit.jupiter.api.Assertions.assertNotEquals("ACCEPTED", publications.status(SELECTION).orElseThrow().status());
	}

	private static void assertRejected(String code, int status, org.junit.jupiter.api.function.Executable call) {
		RequestRejected rejected = assertThrows(RequestRejected.class, call);
		assertEquals(code, rejected.code());
		assertEquals(status, rejected.status());
	}
}
