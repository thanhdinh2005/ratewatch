package com.ratewatch.backend.config;

import com.ratewatch.backend.client.RateApiFailureKind;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The retry arithmetic, isolated from Spring, the clock and the network.
 *
 * <p>Scenarios:
 * <ul>
 *   <li>a transient failure waits {@code initialDelay} on the first retry;</li>
 *   <li>each further retry doubles (multiplier);</li>
 *   <li>the delay never exceeds {@code maxDelay};</li>
 *   <li>permanent failures return {@code null} (give up, do not retry);</li>
 *   <li>the attempt ceiling returns {@code null};</li>
 *   <li>jitter only ever moves the delay inside {@code ± factor}.</li>
 * </ul>
 *
 * <p>Jitter tests use a bound rather than an exact value on purpose: the policy
 * draws from a shared {@code Random}, so the assertion is "inside the window",
 * not "equal to this millisecond".
 */
class RetryPolicyTest {

  private static final Duration INITIAL = Duration.ofSeconds(30);
  private static final Duration MAX = Duration.ofMinutes(30);

  private static RetryPolicy policy(double jitterFactor) {
    return policy(5, jitterFactor);
  }

  /**
   * A policy with room for the attempt number under test.
   *
   * <p>The attempt limit is checked <em>before</em> the cap, so a cap test must
   * not run into it: {@code nextDelay(10, …)} with {@code maxAttempts = 5}
   * returns {@code null}, never a capped delay. That ordering is the policy's
   * contract, not a bug — which is why these tests build their own policy.
   */
  private static RetryPolicy policy(int maxAttempts, double jitterFactor) {
    return new RetryPolicy(new RetryProperties(maxAttempts, INITIAL, 2.0, MAX, jitterFactor));
  }

  @Test
  void firstRetryWaitsTheInitialDelay() {
    Duration delay = policy(0.0).nextDelay(0, RateApiFailureKind.TRANSPORT);

    assertThat(delay).isEqualTo(INITIAL);
  }

  @Test
  void delayGrowsExponentiallyPerAttempt() {
    Duration delay = policy(0.0).nextDelay(3, RateApiFailureKind.TRANSPORT);

    // 30s * 2^3
    assertThat(delay).isEqualTo(Duration.ofMinutes(4));
  }

  @Test
  void delayIsCappedAtMaxDelay() {
    Duration delay = policy(20, 0.0).nextDelay(10, RateApiFailureKind.HTTP_STATUS);

    // 30s * 2^10 would be 8.5 hours; the cap wins.
    assertThat(delay).isEqualTo(MAX);
  }

  @Test
  void permanentFailuresAreNotRetried() {
    assertThat(policy(0.0).nextDelay(0, RateApiFailureKind.PROVIDER_REJECTED)).isNull();
    assertThat(policy(0.0).nextDelay(0, RateApiFailureKind.INVALID_PAYLOAD)).isNull();
  }

  @Test
  void transientFailuresAreRetried() {
    assertThat(policy(0.0).nextDelay(0, RateApiFailureKind.TRANSPORT)).isNotNull();
    assertThat(policy(0.0).nextDelay(0, RateApiFailureKind.HTTP_STATUS)).isNotNull();
  }

  @Test
  void givesUpAtTheAttemptLimit() {
    // maxAttempts = 5 means attempts 0..4 may schedule a retry.
    assertThat(policy(0.0).nextDelay(4, RateApiFailureKind.TRANSPORT)).isNotNull();
    assertThat(policy(0.0).nextDelay(5, RateApiFailureKind.TRANSPORT)).isNull();

    // The limit wins over the cap: attempt 10 would be capped to 30 min, but
    // the policy returns null before doing any arithmetic.
    assertThat(policy(0.0).nextDelay(10, RateApiFailureKind.TRANSPORT)).isNull();
  }

  @Test
  void jitterStaysInsideTheConfiguredWindow() {
    for (int i = 0; i < 50; i++) {
      Duration delay = policy(0.1).nextDelay(0, RateApiFailureKind.TRANSPORT);

      assertThat(delay).isBetween(Duration.ofSeconds(27), Duration.ofSeconds(33));
    }
  }
}
