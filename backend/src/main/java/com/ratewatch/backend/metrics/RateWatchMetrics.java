package com.ratewatch.backend.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class RateWatchMetrics {
  private final Clock clock;

  private static final List<String> OUTCOMES = List.of(
    "saved",
    "skipped",
    "failed",
    "skipped_duplicate"
  );

  private static final List<String> FAILURE_KINDS = List.of(
    "transport",
    "http_status",
    "provider_rejected",
    "invalid_payload",
    "unexpected"
  );

  private static final List<String> CACHE_OUTCOMES = List.of(
    "hit",
    "miss",
    "empty",
    "redis_unavailable",
    "deserialization_failed",
    "unexpected"
  );

  private final Map<String, Counter> attemptsCounters =
    new HashMap<>();

  private final Map<String, Counter> failureCounters =
    new HashMap<>();

  private final Map<String, Counter> cacheLookupCounters =
    new HashMap<>();

  private final Timer syncTimer;

  private final AtomicLong lastSuccessTimestamp =
    new AtomicLong(0);

  private final AtomicLong sourceUpdateTimestamp =
    new AtomicLong(0);

  private final AtomicLong nextRunTimestamp =
    new AtomicLong(0);

  public RateWatchMetrics(Clock clock, MeterRegistry registry) {
    this.clock = clock;

    // Register attempt counters
    for (String outcome : OUTCOMES) {
      attemptsCounters.put(
        outcome,
        Counter.builder("ratewatch.sync.attempts")
          .tag("outcome", outcome)
          .description("Total sync attempts by outcome")
          .register(registry)
      );
    }

    // Register failure counters
    for (String kind : FAILURE_KINDS) {
      failureCounters.put(
        kind,
        Counter.builder("ratewatch.sync.failures")
          .tag("kind", kind)
          .description("Total sync failures by kind")
          .register(registry)
      );
    }

    // Register cache lookup counters
    for (String outcome : CACHE_OUTCOMES) {
      cacheLookupCounters.put(
        outcome,
        Counter.builder("ratewatch.cache.lookups")
          .tag("outcome", outcome)
          .description("Total cache lookups by outcome")
          .register(registry)
      );
    }

    // Register timer
    this.syncTimer = Timer.builder("ratewatch.sync.duration")
      .description("Rate sync execution duration")
      .register(registry);

    // Register gauges
    Gauge.builder(
        "ratewatch.sync.last.success.timestamp",
        lastSuccessTimestamp,
        AtomicLong::get
      ).description("Last successful sync timestamp in epoch seconds")
      .register(registry);

    Gauge.builder(
        "ratewatch.sync.source.updated.timestamp",
        sourceUpdateTimestamp,
        AtomicLong::get
      ).description("Source update timestamp in epoch seconds")
      .register(registry);

    Gauge.builder(
        "ratewatch.sync.next.run.timestamp",
        nextRunTimestamp,
        AtomicLong::get
      ).description("Next scheduled run timestamp in epoch seconds")
      .register(registry);
  }

  public void recordAttempt(String outcome, Duration duration) {
    Counter counter = attemptsCounters.getOrDefault(
      normalize(outcome, OUTCOMES),
      attemptsCounters.get("failed")
    );

    counter.increment();

    if (duration != null && !duration.isNegative()) {
      syncTimer.record(duration);
    }
  }

  public void recordFailure(String kind) {
    String normalizedKind = normalize(kind, FAILURE_KINDS);

    failureCounters.get(normalizedKind).increment();
  }

  public void recordCacheLookup(String outcome) {
    String normalizedOutcome = normalize(outcome, CACHE_OUTCOMES);

    cacheLookupCounters.get(normalizedOutcome).increment();
  }

  public void recordSuccess(Instant sourceUpdatedAt) {
    lastSuccessTimestamp.set(
      clock.instant().getEpochSecond()
    );

    if (sourceUpdatedAt != null) {
      sourceUpdateTimestamp.set(
        sourceUpdatedAt.getEpochSecond()
      );
    }
  }

  public void recordNextRun(Instant nextRunAt) {
    nextRunTimestamp.set(
      nextRunAt == null
        ? 0
        : nextRunAt.getEpochSecond()
    );
  }

  private String normalize(String value, List<String> allowed) {
    if (value == null) {
      return "unexpected";
    }

    String normalized = value.toLowerCase(Locale.ROOT);

    return allowed.contains(normalized)
      ? normalized
      : "unexpected";
  }
}
