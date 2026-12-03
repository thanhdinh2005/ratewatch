package com.ratewatch.backend.client;

import com.ratewatch.backend.config.RateApiProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;

/**
 * Mock implementation of {@link RateApiClient} for US-09 failure simulation.
 *
 * <p>Activated by {@code spring.profiles.active=failure-sim}. Choose the
 * failure mode via {@code app.failure-sim.mode}:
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
 * <p>This bean <em>replaces</em> {@link RealRateApiClient} when the profile is
 * active, because the real client carries {@code @Profile("!failure-sim")}.
 * No {@code @Primary} is involved: two competing beans would be an injection
 * error, not a precedence question.
 */
@Slf4j
@Component
@Profile("failure-sim")
@RequiredArgsConstructor
public class MockRateApiClient implements RateApiClient {

  public enum FailureMode {
    TRANSPORT, HTTP_503, PROVIDER_REJECTED, INVALID_PAYLOAD, SUCCESS
  }

  private final RateApiProperties properties;

  @Override
  public RateApiResponse fetchRate() {
    FailureMode mode = parseMode();

    return switch (mode) {
      case TRANSPORT ->
        throw RateApiException.transport("simulated connect timeout", new java.net.ConnectException("simulated"));
      case HTTP_503 ->
        throw RateApiException.httpStatus(503, "Service Unavailable", new org.springframework.web.client.HttpServerErrorException(HttpStatus.FORBIDDEN));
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

  private FailureMode parseMode() {
    // Allow overriding via query param in baseUrl: https://mock?mode=TRANSPORT
    try {
      String query = new java.net.URI(properties.baseUrl().toString()).getQuery();
      if (query != null) {
        for (String param : query.split("&")) {
          if (param.startsWith("mode=")) {
            return FailureMode.valueOf(param.substring(5).toUpperCase());
          }
        }
      }
    } catch (Exception ignored) {
    }
    return FailureMode.SUCCESS;
  }
}
