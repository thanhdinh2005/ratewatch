package com.ratewatch.backend.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Pins the contract between a business event and the meter it produces:
 * metric name, tag key, tag value, and the value's unit.
 *
 * <p>This is the layer a mocked {@link RateWatchMetrics} cannot test. A
 * scheduler test can prove "recordNextRun was called"; only this test can
 * prove the gauge stores epoch <em>seconds</em> rather than milliseconds,
 * which is the difference between a working alert and one that fires 1000x
 * too early.
 *
 * <p>{@code SimpleMeterRegistry} is deliberate: no Spring context, no HTTP,
 * no scrape. It records values immediately (unlike a step registry), so
 * assertions read the same number the production registry would render.
 */
class RateWatchMetricsTest {
  private SimpleMeterRegistry registry;
  private RateWatchMetrics metrics;

  private static final Instant FIXED_NOW =
    Instant.parse("2026-12-20T00:00:00Z");

  @BeforeEach
  void setUp() {
    registry = new SimpleMeterRegistry();

    Clock clock = Clock.fixed(
      FIXED_NOW,
      ZoneOffset.UTC);

    metrics = new RateWatchMetrics(clock, registry);
  }

  @Test
  void shouldRecordLastSuccessTimestamp() {
    Instant sourceUpdatedAt =
      Instant.parse("2026-12-19T23:00:00Z");

    metrics.recordSuccess(sourceUpdatedAt);

    // registry.get(...) throws MeterNotFoundException on a typo; find()
    // would return null and the failure would surface as an NPE instead.
    Gauge gauge = registry.get(
      "ratewatch.sync.last.success.timestamp"
    ).gauge();

    assertThat(gauge.value())
      .isEqualTo(FIXED_NOW.getEpochSecond());
  }

  // ------------------------------------------------------- sample cases

  /**
   * Sample 1: a known outcome increments exactly one counter, and the same
   * event also lands in the duration timer.
   *
   * <p>Pattern to copy for the remaining outcomes: assert the intended tag is
   * 1, and assert a different tag is still 0, so a counter wired to the wrong
   * tag cannot pass by coincidence.
   */
  @Test
  void recordAttemptIncrementsOnlyTheMatchingOutcome() {
    metrics.recordAttempt("saved", Duration.ofMillis(250));

    assertThat(
      registry.get("ratewatch.sync.attempts")
        .tag("outcome", "saved")
        .counter()
        .count()
    ).isEqualTo(1.0);

    assertThat(
      registry.get("ratewatch.sync.attempts")
        .tag("outcome", "failed")
        .counter()
        .count()
    ).isZero();

    assertThat(
      registry.get("ratewatch.sync.duration")
        .timer()
        .totalTime(TimeUnit.MILLISECONDS)
    ).isCloseTo(250.0, within(1.0));
  }

  /**
   * Sample 2: an unknown outcome must not invent a new label. It folds into
   * {@code failed}, which is the readable choice — an unattributable tick is
   * more useful counted as a failure than as a silent gap.
   */
  @Test
  void recordAttemptFoldsAnUnknownOutcomeIntoFailed() {
    metrics.recordAttempt("something-new", Duration.ofMillis(10));

    assertThat(
      registry.get("ratewatch.sync.attempts")
        .tag("outcome", "failed")
        .counter()
        .count()
    ).isEqualTo(1.0);
  }

  /**
   * Sample 3: failure kinds arrive from the scheduler as enum names
   * ({@code TRANSPORT}), but the Prometheus label is lower-case. This pins
   * the normalization, because a mismatch here silently creates a second
   * series that no alert is watching.
   */
  @Test
  void recordFailureNormalizesTheKindToLowerCase() {
    metrics.recordFailure("TRANSPORT");

    assertThat(
      registry.get("ratewatch.sync.failures")
        .tag("kind", "transport")
        .counter()
        .count()
    ).isEqualTo(1.0);
  }

  /**
   * Sample 4: cache outcomes use a different allow-list from sync outcomes,
   * so this test exists to catch a copy-paste of the wrong list.
   */
  @Test
  void recordCacheLookupUsesTheCacheOutcomeList() {
    metrics.recordCacheLookup("redis_unavailable");

    assertThat(
      registry.get("ratewatch.cache.lookups")
        .tag("outcome", "redis_unavailable")
        .counter()
        .count()
    ).isEqualTo(1.0);

    assertThat(
      registry.get("ratewatch.cache.lookups")
        .tag("outcome", "hit")
        .counter()
        .count()
    ).isZero();
  }

  @Test
  void recordNextRunStoresEpochSeconds() {
    Instant nextRun = Instant.parse("2026-12-20T10:00:00.999Z");

    metrics.recordNextRun(nextRun);

    assertThat(
      registry.get("ratewatch.sync.next.run.timestamp")
        .gauge()
        .value()
    ).isEqualTo((double) nextRun.getEpochSecond());
  }

  @Test
  void recordSuccessWithNullSourceTimestampKeepsPreviousValue() {
    Instant firstSourceUpdate =
      Instant.parse("2026-12-20T09:00:00Z");

    metrics.recordSuccess(firstSourceUpdate);

    metrics.recordSuccess(null);

    assertThat(
      registry.get("ratewatch.sync.source.updated.timestamp")
        .gauge()
        .value()
    ).isEqualTo((double) firstSourceUpdate.getEpochSecond());
  }

  @Test
  void recordAttemptWithNegativeDurationIncrementsCounterButSkipsTimer() {
    metrics.recordAttempt("saved", Duration.ofMillis(-100));

    assertThat(
      registry.get("ratewatch.sync.attempts")
        .tag("outcome", "saved")
        .counter()
        .count()
    ).isEqualTo(1.0);

    assertThat(
      registry.get("ratewatch.sync.duration")
        .timer()
        .count()
    ).isZero();
  }

  @Test
  void recordFailureWithNullKindFoldsIntoUnexpected() {
    metrics.recordFailure(null);

    assertThat(
      registry.get("ratewatch.sync.failures")
        .tag("kind", "unexpected")
        .counter()
        .count()
    ).isEqualTo(1.0);
  }

  @Test
  void recordCacheLookupWithNullOutcomeFoldsIntoUnexpected() {
    metrics.recordCacheLookup(null);

    assertThat(
      registry.get("ratewatch.cache.lookups")
        .tag("outcome", "unexpected")
        .counter()
        .count()
    ).isEqualTo(1.0);
  }
}
