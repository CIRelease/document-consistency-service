package com.manish.consistency.support;

import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Starts every test run from an empty schema: Flyway cleans the test database and then migrates it.
 * Runs once per cached application context. Cleaning is allowed only by the test profile.
 */
@TestConfiguration(proxyBeanMethods = false)
public class CleanMigrateFlywayConfig {

	@Bean
	FlywayMigrationStrategy cleanMigrateStrategy() {
		return flyway -> {
			flyway.clean();
			flyway.migrate();
		};
	}
}
