package com.buffetttest.evaluation;

import java.net.URI;
import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A throwaway schema in the isolated {@code buffett_b02_test} database ({@code B02_TEST_JDBC_*}, README "PostgreSQL 이력
 * 테스트 준비"), migrated with the service's own Flyway scripts and dropped by {@link #clean()}.
 */
public final class IsolatedSchema {

	private final Flyway flyway;
	private final DataSource dataSource;

	private IsolatedSchema(Flyway flyway, DataSource dataSource) {
		this.flyway = flyway;
		this.dataSource = dataSource;
	}

	/** {@code prefix} names the schema after the test family (b02, b04, b50…) so a leftover one is recognisable. */
	public static IsolatedSchema migrate(String prefix) {
		String url = required("B02_TEST_JDBC_URL");
		if (!url.startsWith("jdbc:postgresql://")) {
			throw new IllegalArgumentException("Tests require an explicit PostgreSQL JDBC URL");
		}
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath()) || target.getRawUserInfo() != null
				|| target.getRawQuery() != null || target.getRawFragment() != null) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = required("B02_TEST_JDBC_USER");
		String password = required("B02_TEST_JDBC_PASSWORD");
		String schema = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
		Flyway flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		return new IsolatedSchema(flyway, new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
	}

	public JdbcClient jdbc() {
		return JdbcClient.create(dataSource);
	}

	public TransactionTemplate transaction() {
		return new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	public void clean() {
		flyway.clean();
	}

	private static String required(String key) {
		String value = System.getenv(key);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(key + " is required for the isolated PostgreSQL tests");
		}
		return value;
	}
}
