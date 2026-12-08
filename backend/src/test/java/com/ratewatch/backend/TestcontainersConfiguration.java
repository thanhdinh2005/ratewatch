package com.ratewatch.backend;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.springframework.context.annotation.Bean;

/**
 * Shared Postgres container for integration tests.
 *
 * <p>{@code public} so tests in other packages ({@code repository},
 * {@code scheduler}, …) can {@code @Import} it. A package-private test
 * configuration is only reachable from {@code com.ratewatch.backend} itself.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer<?> postgres() {
		return new PostgreSQLContainer<>("postgres:17");
	}
}
