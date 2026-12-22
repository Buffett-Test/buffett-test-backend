package com.buffetttest.notification.quote;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The quote candidates (V5). Only those whose source was checked are sent: as a quotation once text is filled in. */
@Repository
class QuoteStore {

	private final JdbcClient jdbc;

	QuoteStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	List<Quote> ready() {
		return jdbc.sql("""
				SELECT coalesce(text, gist) AS sentence, text IS NOT NULL AS quoted, author, source, url
				FROM daily_quote WHERE source_checked ORDER BY id
				""").query((rs, row) -> new Quote(rs.getString("sentence"), rs.getBoolean("quoted"), rs.getString("author"),
						rs.getString("source"), rs.getString("url"))).list();
	}
}
