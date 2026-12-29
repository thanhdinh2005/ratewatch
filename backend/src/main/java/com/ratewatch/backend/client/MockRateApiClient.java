package com.ratewatch.backend.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;

/**
 * Mock implementation of {@link RateApiClient} for US-09 failure simulation.
 *
 * <p>Activated by {@code spring.profiles.active=failure-sim}. Choose the
 * failure mode via {@code app.failure-sim.mode} (env {@code FAILURE_SIM_MODE},
 * or {@code -Dapp.failure-sim.mode=...}):
 * <ul>
 *   <li>{@code TRANSPORT} — throws a connect timeout</li>
 *   <li>{@code HTTP_503} — returns HTTP 503</li>
 *   <li>{@code PROVIDER_REJECTED} — 200 with {@code result=error}</li>
 *   <li>{@code INVALID_PAYLOAD} — 200 + success but missing VND/EUR</li>
 *   <li>{@code SUCCESS} — returns a valid payload (default)</li>
 * </ul>
 *
 * <p>Usage in tests or dev:
 * <pre>
 * spring.profiles.active=dev,failure-sim
 * app.failure-sim.mode=TRANSPORT
 * </pre>
 *
 * <p>The mode is resolved once, at startup, so a typo fails the application
 * instead of quietly degrading every tick to SUCCESS — a simulation that
 * silently succeeds proves nothing about retry or backoff.
 *
 * <p>This bean <em>replaces</em> {@link RealRateApiClient} when the profile is
 * active, because the real client carries {@code @Profile("!failure-sim")}.
 * No {@code @Primary} is involved: two competing beans would be an injection
 * error, not a precedence question.
 */
@Slf4j
@Component
@Profile("failure-sim")
public class MockRateApiClient implements RateApiClient {

  public enum FailureMode {
    TRANSPORT, HTTP_503, PROVIDER_REJECTED, INVALID_PAYLOAD, SUCCESS
  }

  private final FailureMode mode;

  public MockRateApiClient(@Value("${app.failure-sim.mode:}") String configuredMode) {
    this.mode = parseMode(configuredMode);
    log.info("failure-sim active: mode={}", mode);
  }

  @Override
  public RateApiResponse fetchRate() {
    return switch (mode) {
      case TRANSPORT ->
        throw RateApiException.transport("simulated connect timeout", new java.net.ConnectException("simulated"));
      case HTTP_503 ->
        throw RateApiException.httpStatus(503, "Service Unavailable",
            new org.springframework.web.client.HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
      case PROVIDER_REJECTED ->
        throw RateApiException.providerRejected("quota-reached");
      case INVALID_PAYLOAD -> new RateApiResponse(
          "success", null, "USD",
          Instant.now().getEpochSecond(), Instant.now().plusSeconds(3600).getEpochSecond(),
          Map.of()); // missing VND/EUR
      case SUCCESS ->
          new RateApiResponse(
              "success", null, "USD",
              Instant.now().getEpochSecond(), Instant.now().plusSeconds(3600).getEpochSecond(),
              Map.of("VND", new java.math.BigDecimal("25779.206142"), "EUR", new java.math.BigDecimal("0.911134")));
    };
  }

  private FailureMode parseMode(String configuredMode) {
    if (configuredMode != null && !configuredMode.isBlank()) {
      try {
        return FailureMode.valueOf(configuredMode.trim().toUpperCase());
      } catch (IllegalArgumentException e) {
        throw new IllegalStateException(
            "app.failure-sim.mode must be one of " + Arrays.toString(FailureMode.values())
                + " but was '" + configuredMode + "'", e);
      }
    }
    return FailureMode.SUCCESS;
  }
}
