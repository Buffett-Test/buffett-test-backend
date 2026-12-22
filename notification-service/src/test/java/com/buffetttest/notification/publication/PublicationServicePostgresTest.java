package com.buffetttest.notification.publication;

import static com.buffetttest.notification.Examples.JSON;
import static com.buffetttest.notification.Examples.example;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import com.buffetttest.notification.Notice;
import com.buffetttest.notification.RequestRejected;
import com.buffetttest.notification.alert.AdminAlerts;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * B04-01·B04-02 against an isolated PostgreSQL schema (same B02_TEST_JDBC_* database as the evaluation service tests).
 * Telegram is a test double: the channel and the admin chat are only chat IDs here.
 */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class PublicationServicePostgresTest {

	private static final String CHANNEL = "-100channel";
	private static final String ADMIN = "-100admin";
	private static final Instant MONDAY = Instant.parse("2026-12-21T00:00:03Z");

	private Flyway flyway;
	private boolean migrated;
	private JdbcClient jdbc;
	private PublicationStore store;
	private final TelegramClient telegram = mock(TelegramClient.class);
	private final MutableClock clock = new MutableClock(MONDAY);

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
		String schema = "b04_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
		store = new PublicationStore(jdbc, JSON);
		when(telegram.configured()).thenReturn(true);
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (migrated) {
			flyway.clean();
		}
	}

	private PublicationService service() {
		return new PublicationService(store, telegram, new AdminAlerts(telegram, ADMIN, clock), CHANNEL, clock);
	}

	// --- accept: one record per selectionId ---

	@Test
	void aRepeatedRequestReturnsTheExistingStateAndADifferentBodyConflicts() {
		PublicationService service = service();
		Map<String, Object> body = example("notification-publish-request");

		PublicationService.Accepted first = service.accept(body);
		assertEquals(new PublicationService.Accepted("SEL-2026W51-FULL", "ACCEPTED"), first);
		assertJsonEquals(example("notification-publish-accepted"), first);

		Map<String, Object> reordered = new LinkedHashMap<>();
		List<String> keys = new ArrayList<>(body.keySet());
		java.util.Collections.reverse(keys);
		keys.forEach(key -> reordered.put(key, body.get(key)));
		assertEquals(first, service.accept(reordered));

		Map<String, Object> changed = example("notification-publish-request");
		changed.put("reportUrl", "https://example.invalid/r/another");
		RequestRejected conflict = assertThrows(RequestRejected.class, () -> service.accept(changed));
		assertEquals("PUBLICATION_CONFLICT", conflict.code());
		assertEquals(409, conflict.status());

		assertEquals(1, jdbc.sql("SELECT count(*) FROM publication").query(Integer.class).single());
		verify(telegram, never()).send(anyString(), anyString());
	}

	@Test
	void twoSimultaneousRequestsKeepOneRecord() throws Exception {
		PublicationService service = service();
		try (var workers = Executors.newFixedThreadPool(2)) {
			CountDownLatch begin = new CountDownLatch(1);
			List<Future<PublicationService.Accepted>> results = new ArrayList<>();
			for (int i = 0; i < 2; i++) {
				results.add(workers.submit(() -> {
					begin.await();
					return service.accept(example("notification-publish-request"));
				}));
			}
			begin.countDown();
			for (Future<PublicationService.Accepted> result : results) {
				assertEquals("ACCEPTED", result.get().status());
			}
		}
		assertEquals(1, jdbc.sql("SELECT count(*) FROM publication").query(Integer.class).single());
	}

	@Test
	void anUnknownSelectionHasNoStatus() {
		assertTrue(service().status("SEL-NONE").isEmpty());
	}

	// --- delivery ---

	@Test
	void aDuePublicationIsPostedOnceAndARepeatedRequestDoesNotPostAgain() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(42));
		Map<String, Object> body = example("notification-publish-request");
		service.accept(body);

		service.deliverDue();

		PublicationService.Status status = service.status("SEL-2026W51-FULL").orElseThrow();
		assertJsonEquals(example("notification-publish-status"), status);
		verify(telegram).send(CHANNEL, PublicationMessage.text(Publication.parse(body)));
		assertEquals(42L, jdbc.sql("SELECT message_id FROM publication").query(Long.class).single());

		assertEquals(new PublicationService.Accepted("SEL-2026W51-FULL", "POSTED"), service.accept(body));
		service.deliverDue();
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
		// The admin hears of the post once, without the report link.
		ArgumentCaptor<String> published = ArgumentCaptor.forClass(String.class);
		verify(telegram, times(1)).send(eq(ADMIN), published.capture());
		assertTrue(published.getValue().startsWith("[관리자 알림] PUBLISHED\n선정 ID: SEL-2026W51-FULL\n"));
		assertTrue(published.getValue().contains("설명: 후보 1곳을 채널에 게시했습니다 (2026-12-19 기준)"), published.getValue());
		assertFalse(published.getValue().contains("http"), "no report link in admin alerts");
	}

	@Test
	void aNormalZeroWeekIsPostedWithoutALink() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(7));
		service.accept(example("notification-publish-no-candidates"));

		service.deliverDue();

		ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
		verify(telegram).send(eq(CHANNEL), text.capture());
		assertTrue(text.getValue().startsWith("이번 주 신규 관찰 후보 없음"));
		assertFalse(text.getValue().contains("http"));
		assertTrue(text.getValue().endsWith(Notice.TEXT));
		assertEquals("POSTED", service.status("SEL-2026W51-ZERO").orElseThrow().status());
	}

	@Test
	void aLostAnswerIsUnknownAlertsTheAdminAndIsNeverSentAgain() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Lost("timeout"));
		when(telegram.send(eq(ADMIN), anyString())).thenReturn(new TelegramClient.Posted(1));
		Map<String, Object> body = example("notification-publish-request");
		service.accept(body);

		service.deliverDue();

		assertJsonEquals(example("notification-publish-unknown"), service.status("SEL-2026W51-FULL").orElseThrow());
		ArgumentCaptor<String> alert = ArgumentCaptor.forClass(String.class);
		verify(telegram).send(eq(ADMIN), alert.capture());
		assertTrue(alert.getValue().contains("TELEGRAM_UNKNOWN"), alert.getValue());
		assertTrue(alert.getValue().contains("SEL-2026W51-FULL"));
		assertFalse(alert.getValue().contains("http"), "no report link in admin alerts");
		assertTrue(alert.getValue().endsWith(Notice.TEXT));

		clock.advance(Duration.ofHours(1));
		assertEquals("UNKNOWN", service.accept(body).status());
		service.deliverDue();
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
	}

	@Test
	void aRejectionFailsAtOnceAndAlertsTheAdmin() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Rejected(403));
		service.accept(example("notification-publish-request"));

		service.deliverDue();
		clock.advance(Duration.ofMinutes(10));
		service.deliverDue();

		assertJsonEquals(example("notification-publish-failed"), service.status("SEL-2026W51-FULL").orElseThrow());
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
		ArgumentCaptor<String> alert = ArgumentCaptor.forClass(String.class);
		verify(telegram).send(eq(ADMIN), alert.capture());
		assertTrue(alert.getValue().contains("TELEGRAM_FAILED"), alert.getValue());
	}

	@Test
	void tooManyRequestsAreRetriedAtMostThreeTimesThenFail() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Retry(Duration.ofSeconds(20)));
		service.accept(example("notification-publish-request"));

		service.deliverDue();
		assertEquals("ACCEPTED", service.status("SEL-2026W51-FULL").orElseThrow().status());
		clock.advance(Duration.ofSeconds(10));
		service.deliverDue();
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
		for (int retry = 1; retry <= 3; retry++) {
			clock.advance(Duration.ofSeconds(20));
			service.deliverDue();
			verify(telegram, times(1 + retry)).send(eq(CHANNEL), anyString());
		}

		PublicationService.Status status = service.status("SEL-2026W51-FULL").orElseThrow();
		assertEquals("FAILED", status.status());
		assertEquals(4, status.attempts());
		assertEquals(new PublicationService.Error("TELEGRAM_UNAVAILABLE", "텔레그램에 연결하지 못해 게시하지 못했습니다"),
				status.error(), "certainly not posted, but not a rejection");
		clock.advance(Duration.ofMinutes(5));
		service.deliverDue();
		verify(telegram, times(4)).send(eq(CHANNEL), anyString());
		ArgumentCaptor<String> alert = ArgumentCaptor.forClass(String.class);
		verify(telegram).send(eq(ADMIN), alert.capture());
		assertTrue(alert.getValue().contains("TELEGRAM_FAILED"), alert.getValue());
		assertTrue(alert.getValue().contains("TELEGRAM_UNAVAILABLE"), alert.getValue());
	}

	@Test
	void aRetryThatWouldEndPastFiveMinutesFailsInstead() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Retry(Duration.ofMinutes(6)));
		service.accept(example("notification-publish-request"));

		service.deliverDue();

		PublicationService.Status status = service.status("SEL-2026W51-FULL").orElseThrow();
		assertEquals("FAILED", status.status());
		assertEquals("TELEGRAM_UNAVAILABLE", status.error().code());
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
	}

	@Test
	void aConnectionFailureIsRetriedAndCanStillBePosted() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Retry(Duration.ZERO),
				new TelegramClient.Posted(9));
		service.accept(example("notification-publish-request"));

		service.deliverDue();
		assertEquals("ACCEPTED", service.status("SEL-2026W51-FULL").orElseThrow().status());
		assertTrue(jdbc.sql("SELECT send_started_at IS NULL FROM publication").query(Boolean.class).single(),
				"a send that certainly did not happen is not left as started");
		clock.advance(Duration.ofMinutes(1));
		service.deliverDue();

		PublicationService.Status status = service.status("SEL-2026W51-FULL").orElseThrow();
		assertEquals("POSTED", status.status());
		assertEquals(2, status.attempts());
	}

	// --- restart ---

	@Test
	void aRestartDuringASendMakesItUnknownAndASendNotYetStartedGoesOut() {
		PublicationService before = service();
		before.accept(example("notification-publish-request"));
		before.accept(example("notification-publish-no-candidates"));
		// The process stopped after recording the start of the first send, before Telegram answered.
		assertTrue(store.claimDue(clock.instant().atOffset(ZoneOffset.UTC)).isPresent());

		PublicationService after = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(5));
		when(telegram.send(eq(ADMIN), anyString())).thenReturn(new TelegramClient.Posted(6));
		// The first scheduled run settles the interrupted send before claiming anything.
		after.deliverDue();
		after.deliverDue();

		assertEquals("UNKNOWN", after.status("SEL-2026W51-FULL").orElseThrow().status());
		assertEquals("TELEGRAM_RESPONSE_LOST", after.status("SEL-2026W51-FULL").orElseThrow().error().code());
		assertEquals("POSTED", after.status("SEL-2026W51-ZERO").orElseThrow().status());
		ArgumentCaptor<String> channel = ArgumentCaptor.forClass(String.class);
		verify(telegram, times(1)).send(eq(CHANNEL), channel.capture());
		assertTrue(channel.getValue().startsWith("이번 주 신규 관찰 후보 없음"));
		ArgumentCaptor<String> alert = ArgumentCaptor.forClass(String.class);
		verify(telegram, times(2)).send(eq(ADMIN), alert.capture());
		assertTrue(alert.getAllValues().get(0).contains("TELEGRAM_UNKNOWN"));
		assertTrue(alert.getAllValues().get(0).contains("안내: 채널에 이 글이 없음을 확인한 뒤에만 /resend SEL-2026W51-FULL 로"));
		assertTrue(alert.getAllValues().get(1).contains("PUBLISHED\n선정 ID: SEL-2026W51-ZERO"));
		assertTrue(alert.getAllValues().get(1).contains("신규 관찰 후보 없음 공지를 채널에 게시했습니다"));
	}

	@Test
	void aSendStartedByThisProcessIsNeverTakenForAnInterruptedOne() {
		// Left ACCEPTED with no start by the previous process (accepted while Telegram settings were missing, or
		// waiting for a retry), so the first scheduled run after the restart claims it.
		service().accept(example("notification-publish-request"));
		PublicationService after = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenAnswer(call -> {
			// Recovery arriving while this process's send is in flight, as the ApplicationReadyEvent listener did:
			// scheduled runs begin before that event.
			after.recoverInterrupted();
			return new TelegramClient.Posted(8);
		});

		after.deliverDue();

		PublicationService.Status status = after.status("SEL-2026W51-FULL").orElseThrow();
		assertEquals("POSTED", status.status());
		assertNull(status.error());
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
		// Only the PUBLISHED alert: the send was never taken for an interrupted one.
		verify(telegram, times(1)).send(eq(ADMIN), anyString());
		verify(telegram, never()).send(eq(ADMIN), contains("TELEGRAM_"));
	}

	@Test
	void withoutTelegramSettingsNothingIsClaimedOrSent() {
		when(telegram.configured()).thenReturn(false);
		PublicationService service = service();
		service.accept(example("notification-publish-request"));

		service.deliverDue();

		verify(telegram, never()).send(anyString(), anyString());
		assertEquals("ACCEPTED", service.status("SEL-2026W51-FULL").orElseThrow().status());
		assertTrue(jdbc.sql("SELECT send_started_at IS NULL FROM publication").query(Boolean.class).single());
	}

	@Test
	void withoutAChannelNothingIsClaimedOrSent() {
		PublicationService service = new PublicationService(store, telegram, new AdminAlerts(telegram, ADMIN, clock), "",
				clock);
		service.accept(example("notification-publish-request"));

		service.deliverDue();

		verify(telegram, never()).send(anyString(), anyString());
	}

	// --- record ---

	@Test
	void aFinishedPublicationIsNeverRewrittenOrDeleted() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(42));
		service.accept(example("notification-publish-request"));
		service.deliverDue();

		assertThrows(DataAccessException.class,
				() -> jdbc.sql("UPDATE publication SET status = 'ACCEPTED', posted_at = NULL, message_id = NULL").update());
		assertThrows(DataAccessException.class,
				() -> jdbc.sql("UPDATE publication SET request = '{}'::jsonb").update());
		assertThrows(DataAccessException.class, () -> jdbc.sql("DELETE FROM publication").update());
		assertEquals("POSTED", service.status("SEL-2026W51-FULL").orElseThrow().status());
	}

	@Test
	void theRequestAndItsMessageAreFrozenWhenAccepted() {
		service().accept(example("notification-publish-request"));
		assertThrows(DataAccessException.class,
				() -> jdbc.sql("UPDATE publication SET message = 'changed'").update());
		assertNotNull(jdbc.sql("SELECT message FROM publication").query(String.class).single());
	}

	// --- admin alerts from the evaluation service ---

	@Test
	void anAdminAlertIsSentOnceToTheAdminChatOnly() {
		when(telegram.send(eq(ADMIN), anyString())).thenReturn(new TelegramClient.Lost("timeout"));
		AdminAlerts alerts = new AdminAlerts(telegram, ADMIN, clock);

		alerts.send(AdminAlerts.Alert.parse(example("notification-admin-alert")));

		verify(telegram, times(1)).send(eq(ADMIN), anyString());
		verify(telegram, never()).send(eq(CHANNEL), anyString());
	}

	@Test
	void aResendThatPostsIsAnnouncedOnceAndTheFailureBeforeItPointsToResend() {
		PublicationService service = service();
		var resends = new PublicationResends(store, telegram, new AdminAlerts(telegram, ADMIN, clock), service, CHANNEL,
				clock);
		when(telegram.send(eq(ADMIN), anyString())).thenReturn(new TelegramClient.Posted(1));
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Rejected(403),
				new TelegramClient.Posted(77));
		service.accept(example("notification-publish-request"));
		service.deliverDue();

		assertEquals("POSTED", resends.resend("SEL-2026W51-FULL", false).status());
		assertThrows(RequestRejected.class, () -> resends.resend("SEL-2026W51-FULL", true));
		service.deliverDue();

		ArgumentCaptor<String> alerts = ArgumentCaptor.forClass(String.class);
		verify(telegram, times(2)).send(eq(ADMIN), alerts.capture());
		assertTrue(alerts.getAllValues().get(0).startsWith("[관리자 알림] TELEGRAM_FAILED"));
		assertTrue(alerts.getAllValues().get(0).contains("안내: 원인을 확인한 뒤 /resend SEL-2026W51-FULL 로 다시 보낼 수 있습니다"));
		assertTrue(alerts.getAllValues().get(1).startsWith("[관리자 알림] PUBLISHED\n선정 ID: SEL-2026W51-FULL\n"));
		assertTrue(alerts.getAllValues().get(1)
				.contains("설명: 후보 1곳을 채널에 게시했습니다 (2026-12-19 기준). 관리자 재게시 1회차"));
		assertFalse(alerts.getAllValues().get(1).contains("http"));
	}

	@Test
	void aPublishedAlertThatFailsLeavesThePostAsItIs() {
		PublicationService service = service();
		when(telegram.send(eq(CHANNEL), anyString())).thenReturn(new TelegramClient.Posted(42));
		when(telegram.send(eq(ADMIN), anyString())).thenThrow(new IllegalStateException("admin chat down"));
		service.accept(example("notification-publish-request"));

		service.deliverDue();
		service.deliverDue();

		assertEquals("POSTED", service.status("SEL-2026W51-FULL").orElseThrow().status());
		verify(telegram, times(1)).send(eq(CHANNEL), anyString());
		verify(telegram, times(1)).send(eq(ADMIN), anyString());
	}

	private static void assertJsonEquals(Map<String, Object> expected, Object actual) {
		JsonNode left = JSON.valueToTree(expected);
		JsonNode right = JSON.valueToTree(actual);
		assertEquals(left, right);
	}

	private static String requiredEnvironment(String key) {
		String value = System.getenv(key);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(key + " is required for the isolated PostgreSQL tests");
		}
		return value;
	}

	static final class MutableClock extends Clock {
		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}
}
