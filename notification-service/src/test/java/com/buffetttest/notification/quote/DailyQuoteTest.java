package com.buffetttest.notification.quote;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import com.buffetttest.notification.Notice;
import com.buffetttest.notification.telegram.TelegramClient;

/** Decision record §57: one quote on weekday mornings. Telegram is a test double. */
class DailyQuoteTest {

	private static final String CHANNEL = "-100channel";
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final LocalDate MONDAY = LocalDate.of(2026, 12, 28);
	private static final List<Quote> ENOUGH = quotes(30);

	private final TelegramClient telegram = mock(TelegramClient.class);

	@BeforeEach
	void telegramAnswers() {
		when(telegram.configured()).thenReturn(true);
		when(telegram.sendSilently(anyString(), anyString())).thenReturn(new TelegramClient.Posted(1));
	}

	@Test
	void itRunsAtFiveToNineSeoulTimeOnWeekdaysOnly() throws NoSuchMethodException {
		Scheduled schedule = DailyQuote.class.getDeclaredMethod("send").getAnnotation(Scheduled.class);
		CronExpression cron = CronExpression.parse(schedule.cron());
		assertEquals("Asia/Seoul", schedule.zone());

		ZonedDateTime friday = MONDAY.minusDays(3).atTime(8, 0).atZone(KST);
		ZonedDateTime first = cron.next(friday);
		assertEquals(MONDAY.minusDays(3).atTime(8, 55).atZone(KST), first);
		assertEquals(MONDAY.atTime(8, 55).atZone(KST), cron.next(first));
	}

	@Test
	void thePostIsTheQuoteItsAuthorAndSourceWithoutTheNotice() {
		Quote quote = new Quote("시험 문장", true, "시험 인물", "시험 책(2000)", "https://example.invalid/a");
		assertEquals("오늘의 명언\n\n\"시험 문장\"\n— 시험 인물, 시험 책(2000)", quote.message());
		assertFalse(quote.message().contains(Notice.TEXT));
	}

	@Test
	void aParaphraseSaysSoAndIsNotPutInQuotationMarks() {
		String message = new Quote("풀어 쓴 문장.", false, "시험 인물", "시험 책(2000)", "https://example.invalid/a").message();
		assertEquals("오늘의 투자 한마디\n\n풀어 쓴 문장.\n\n시험 인물, 시험 책(2000)의 내용을 풀어 씀\n원문: https://example.invalid/a",
				message);
		assertFalse(message.contains(Notice.TEXT));
	}

	@Test
	void aManualPostIsOneOfTheReadyQuotesAtRandomAndIsSentAsShown() {
		DailyQuote service = service(quotes(3), CHANNEL);
		HashSet<String> seen = new HashSet<>();
		for (int i = 0; i < 200; i++) {
			seen.add(service.random());
		}
		assertEquals(new HashSet<>(quotes(3).stream().map(Quote::message).toList()), seen);
		verify(telegram, never()).sendSilently(any(), any());

		assertEquals(new TelegramClient.Posted(1), service.sendNow("미리 본 글"));
		verify(telegram, times(1)).sendSilently(CHANNEL, "미리 본 글");
	}

	@Test
	void thereIsNoManualPostWithoutQuotesAChannelOrAToken() {
		assertEquals(null, service(List.of(), CHANNEL).random());
		assertEquals(null, service(ENOUGH, " ").random());
		when(telegram.configured()).thenReturn(false);
		assertEquals(null, service(ENOUGH, CHANNEL).random());
	}

	@Test
	void aParaphraseWithoutALinkLeavesTheLinkLineOut() {
		assertEquals("오늘의 투자 한마디\n\n풀어 쓴 문장.\n\n시험 인물, 시험 책(2000)의 내용을 풀어 씀",
				new Quote("풀어 쓴 문장.", false, "시험 인물", "시험 책(2000)", null).message());
	}

	@Test
	void theQuoteFollowsTheSeoulDate() {
		// 08:55 on Monday in Seoul is still Sunday in UTC.
		service(ENOUGH, CHANNEL).send();
		verify(telegram).sendSilently(CHANNEL, DailyQuote.pick(ENOUGH, MONDAY).message());
	}

	@Test
	void nothingIsSentWithoutQuotesATokenOrAChannel() {
		service(List.of(), CHANNEL).send();
		service(ENOUGH, " ").send();
		when(telegram.configured()).thenReturn(false);
		service(ENOUGH, CHANNEL).send();
		verify(telegram, never()).sendSilently(any(), any());
	}

	@Test
	void aFailedSendIsNotRetriedAndDoesNotStopTheSchedule() {
		for (TelegramClient.Result result : List.of(new TelegramClient.Rejected(403),
				new TelegramClient.Retry(Duration.ofSeconds(1)), new TelegramClient.Lost("HTTP 502"))) {
			TelegramClient failing = mock(TelegramClient.class);
			when(failing.configured()).thenReturn(true);
			when(failing.sendSilently(anyString(), anyString())).thenReturn(result);
			assertDoesNotThrow(new DailyQuote(failing, CHANNEL, mondayMorning(), () -> ENOUGH)::send);
			verify(failing, times(1)).sendSilently(anyString(), anyString());
		}
	}

	@Test
	void aRoundOfWeekdaysUsesEveryQuoteOnce() {
		for (int size : new int[] {1, 2, 7, 10, 33}) {
			List<Quote> quotes = quotes(size);
			List<Quote> sent = weekdays(size * 6).stream().map(day -> DailyQuote.pick(quotes, day)).toList();
			// The first day may fall inside a round: skip to the next round's start.
			int start = IntStream.range(0, size).filter(i -> new HashSet<>(sent.subList(i, i + size)).size() == size
					&& new HashSet<>(sent.subList(i + size, i + 2 * size)).size() == size
					&& new HashSet<>(sent.subList(i + 2 * size, i + 3 * size)).size() == size).findFirst().orElse(-1);
			assertTrue(start >= 0, "size " + size);
		}
	}

	@Test
	void aQuoteDoesNotComeBackWithinHalfARoundEvenWhenTheListIsShuffledAgain() {
		int size = 31;
		List<Quote> quotes = quotes(size);
		Map<Quote, Integer> last = new HashMap<>();
		List<LocalDate> days = weekdays(size * 60);
		for (int i = 0; i < days.size(); i++) {
			Integer before = last.put(DailyQuote.pick(quotes, days.get(i)), i);
			assertTrue(before == null || i - before > size / 2, "came back after " + (before == null ? 0 : i - before));
		}
	}

	@Test
	void theOrderIsShuffledAndChangesBetweenRounds() {
		int size = 30;
		List<Quote> quotes = quotes(size);
		List<Quote> sent = weekdays(size * 3).stream().map(day -> DailyQuote.pick(quotes, day)).toList();
		assertNotEquals(sent.subList(0, size), sent.subList(size, 2 * size));
		assertNotEquals(quotes, sent.subList(0, size));
	}

	private DailyQuote service(List<Quote> quotes, String channel) {
		return new DailyQuote(telegram, channel, mondayMorning(), () -> quotes);
	}

	private static Clock mondayMorning() {
		Instant now = MONDAY.atTime(8, 55).atZone(KST).toInstant();
		return Clock.fixed(now, ZoneId.of("UTC"));
	}

	private static List<Quote> quotes(int size) {
		return IntStream.range(0, size).mapToObj(i -> new Quote("문장 " + i, false, "인물", "출처", null)).toList();
	}

	private static List<LocalDate> weekdays(int count) {
		List<LocalDate> days = new ArrayList<>();
		for (LocalDate day = MONDAY; days.size() < count; day = day.plusDays(1)) {
			if (day.getDayOfWeek().compareTo(DayOfWeek.SATURDAY) < 0) {
				days.add(day);
			}
		}
		return days;
	}
}
