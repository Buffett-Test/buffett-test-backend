package com.buffetttest.notification.quote;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The quote candidates (V5). Only those whose text is filled in are sent. */
@Repository
class QuoteStore {

	private final JdbcClient jdbc;

	QuoteStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	List<Quote> ready() {
		return jdbc.sql("SELECT text, author, source FROM daily_quote WHERE text IS NOT NULL ORDER BY id")
				.query((rs, row) -> new Quote(rs.getString("text"), rs.getString("author"), rs.getString("source"))).list();
	}
}
