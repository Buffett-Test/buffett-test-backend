package com.buffetttest.notification.quote;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * One value investor's quote to the channel on weekday mornings, without a sound (decision record §57). Nothing is
 * stored: the date alone decides the quote. A send that fails is logged and that day is skipped.
 */
@Component
class DailyQuote {

	private static final Logger log = LoggerFactory.getLogger(DailyQuote.class);
	private static final String KST = "Asia/Seoul";
	/** A Monday, so that days since then divide into weeks. */
	private static final LocalDate FIRST_MONDAY = LocalDate.of(2026, 1, 5);

	private final TelegramClient telegram;
	private final String chatId;
	private final Clock clock;
	private final Supplier<List<Quote>> quotes;

	@Autowired
	DailyQuote(TelegramClient telegram, @Value("${telegram.channel-id:}") String chatId) {
		this(telegram, chatId, Clock.systemUTC(), DailyQuote::bundled);
	}

	DailyQuote(TelegramClient telegram, String chatId, Clock clock, Supplier<List<Quote>> quotes) {
		this.telegram = telegram;
		this.chatId = chatId == null ? "" : chatId.trim();
		this.clock = clock;
		this.quotes = quotes;
	}

	@Scheduled(cron = "0 55 8 * * MON-FRI", zone = KST)
	void send() {
		List<Quote> all = quotes.get();
		if (all.isEmpty() || !telegram.configured() || chatId.isEmpty()) {
			log.info("Daily quote not sent: no quotes, bot token or channel");
			return;
		}
		TelegramClient.Result result = telegram.sendSilently(chatId,
				pick(all, LocalDate.now(clock.withZone(ZoneId.of(KST)))).message());
		if (result instanceof TelegramClient.Posted) {
			log.info("Daily quote posted");
		} else {
			log.warn("Daily quote skipped today: {}", result);
		}
	}

	/**
	 * The order of one round, shuffled again each round. The two halves are shuffled separately, so a quote late in one
	 * round cannot come back early in the next.
	 */
	private static List<Quote> order(List<Quote> all, long round) {
		List<Quote> order = new ArrayList<>(all);
		Collections.shuffle(order, new SplittableRandom(0)); // fixed: mixes the authors across the halves
		SplittableRandom random = new SplittableRandom(round);
		int half = order.size() / 2;
		Collections.shuffle(order.subList(0, half), random);
		Collections.shuffle(order.subList(half, order.size()), random);
		return order;
	}

	/** The quote of a weekday: counted in weekdays, so a round uses every quote once. */
	static Quote pick(List<Quote> all, LocalDate weekday) {
		long days = weekday.toEpochDay() - FIRST_MONDAY.toEpochDay();
		long weekdays = Math.floorDiv(days, 7L) * 5 + Math.floorMod(days, 7L);
		return order(all, Math.floorDiv(weekdays, (long) all.size())).get((int) Math.floorMod(weekdays, (long) all.size()));
	}

	/** Read when needed, so an unreadable file costs a quote and never the start of the service. */
	static List<Quote> bundled() {
		try (InputStream file = DailyQuote.class.getResourceAsStream("/quotes.json")) {
			return JsonMapper.builder().build().readValue(file, new TypeReference<>() {});
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}
}
