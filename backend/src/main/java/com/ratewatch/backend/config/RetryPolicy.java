package com.ratewatch.backend.config;

import com.ratewatch.backend.client.RateApiFailureKind;

import java.time.Duration;
import java.util.Random;

/**
 * Pure retry policy: given an attempt number (0-based) and the failure kind,
 * returns the delay before the next attempt, or {@code null} if the failure
 * is not retryable or the attempt limit is reached.
 *
 * <p>Exponential backoff with jitter:
 * <pre>
 *   base = initialDelay * multiplier^attempt
 *   capped = min(base, maxDelay)
 *   jittered = capped * (1 ± jitterFactor)   // uniform in [1-jitter, 1+jitter]
 * </pre>
 *
 * <p>New to you: this is a <em>record</em> with no Spring annotations — it's
 * instantiated by the scheduler, not by Spring. That makes it trivially
 * testable: no context, no mocks, just {@code new RetryPolicy(props).nextDelay(...)}.
 *
 * <p>Retryability rules (encode your policy here, not in the scheduler):
 * <ul>
 *   <li>{@code TRANSPORT} (timeout, DNS, connection reset) → retryable</li>
 *   <li>{@code HTTP_STATUS} 5xx → retryable; 429 → retryable (honour Retry-After later)</li>
 *   <li>{@code PROVIDER_REJECTED} (200 + error result) → NOT retryable</li>
 *   <li>{@code INVALID_PAYLOAD} (200 + success but missing fields) → NOT retryable</li>
 * </ul>
 */
public record RetryPolicy(RetryProperties properties) {

  private static final Random RNG = new Random();

  /**
   * @param attempt 0 for the first retry, 1 for the second, etc.
   * @return delay before the next attempt, or {@code null} if give up
   */
  public Duration nextDelay(int attempt, RateApiFailureKind kind) {
    if (!isRetryable(kind)) {
      return null;
    }
    if (attempt >= properties.maxAttempts()) {
      return null;
    }

    // base = initialDelay * multiplier^attempt
    double baseMillis = properties.initialDelay().toMillis() * Math.pow(properties.multiplier(), attempt);
    double cappedMillis = Math.min(baseMillis, properties.maxDelay().toMillis());

    // jitter: uniform in [1 - jitterFactor, 1 + jitterFactor]
    double jitter = 1.0 + properties.jitterFactor() * (RNG.nextDouble() * 2 - 1);
    long jitteredMillis = Math.round(cappedMillis * jitter);

    // final safety cap
    long finalMillis = Math.min(jitteredMillis, properties.maxDelay().toMillis());
    return Duration.ofMillis(finalMillis);
  }

  /** Retryable = transient failures only. Permanent failures (bad request, bad payload) stop immediately. */
  private boolean isRetryable(RateApiFailureKind kind) {
    return switch (kind) {
      case TRANSPORT -> true;
      case HTTP_STATUS -> true; // includes 5xx and 429; Retry-After handling can be added later
      case PROVIDER_REJECTED, INVALID_PAYLOAD -> false;
    };
  }
}