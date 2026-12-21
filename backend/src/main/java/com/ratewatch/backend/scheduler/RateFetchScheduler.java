package com.ratewatch.backend.scheduler;

import com.ratewatch.backend.client.RateApiException;
import com.ratewatch.backend.config.RetryPolicy;
import com.ratewatch.backend.config.ScheduleProperties;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.metrics.RateWatchMetrics;
import com.ratewatch.backend.repository.RateHistoryRepository;
import com.ratewatch.backend.usecase.FetchRateUseCase;
import com.ratewatch.backend.usecase.SyncResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * The US-02 loop: wake up, run one sync, decide when to wake up again.
 *
 * <p>Shape: self-scheduling. There is no {@code @Scheduled} method and no
 * {@code @EnableScheduling}; each tick schedules its own successor through the
 * {@link TaskScheduler} bean. That is the only way the next run can be placed
 * at the provider's {@code next_update_at} instead of on a fixed grid.
 *
 * <p>Two invariants this class must never break:
 * <ol>
 *   <li>Every tick ends with a scheduled successor, including on failure —
 *       otherwise the chain dies silently and the app looks healthy while
 *       fetching nothing.</li>
 *   <li>The delay is always clamped between {@code minDelay} and
 *       {@code maxDelay} — otherwise a past timestamp becomes a busy loop and
 *       a nonsense future one parks the scheduler for years.</li>
 * </ol>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RateFetchScheduler {

  private final FetchRateUseCase fetchRateUseCase;
  private final RateHistoryRepository rateHistoryRepository;
  private final TaskScheduler taskScheduler;
  private final Clock clock;
  private final ScheduleProperties scheduleProperties;
  private final RetryPolicy retryPolicy;
  private int consecutiveFailures = 0;
  private final RateWatchMetrics metrics;

  @EventListener(ApplicationReadyEvent.class)
  public void bootstrap() {
    if (!scheduleProperties.enabled()) {
      log.info("rate_scheduler.disabled");
      return;
    }

    log.info(
        "rate_scheduler.started minDelay={} maxDelay={} fallbackDelay={}",
        scheduleProperties.minDelay(),
        scheduleProperties.maxDelay(),
        scheduleProperties.fallbackDelay());

    // First tick runs immediately: after downtime the schedule is stale by
    // definition, and the dedup in the use case makes a redundant fetch cheap.
    scheduleNextRun(clock.instant());
  }

  private void tick() {
    Instant startedAt = clock.instant();
    SyncResult result = null;
    String outcome = "FAILED";
    Instant nextRunAt = null;
    String failureKind = null;

    try {
      result = fetchRateUseCase.execute();
      outcome = result.outcome().name();
      consecutiveFailures = 0;

    } catch (RateApiException e) {
      failureKind = e.getKind().name();
      Instant now = clock.instant();

      Duration retryDelay =
        retryPolicy.nextDelay(consecutiveFailures, e.getKind());

      if (retryDelay != null) {
        consecutiveFailures++;
        nextRunAt = now.plus(retryDelay);

        log.info(
          "rate_scheduler.retry attempt={} kind={} delay={} nextRunAt={}",
          consecutiveFailures, e.getKind(), retryDelay, nextRunAt
        );
      } else {
        // Permanent failure or retry attempts exhausted.
        consecutiveFailures = 0;
        nextRunAt = now.plus(fallbackDelay());
      }

    } catch (DataIntegrityViolationException e) {
      outcome = "SKIPPED_DUPLICATE";
      consecutiveFailures = 0;
      log.warn("rate_scheduler.skipped ");
    } catch (Exception e) {
      // Unexpected application failure: do not retry blindly.
      failureKind = "unexpected";
      log.error("rate_scheduler.unexpected_failure", e);

      consecutiveFailures = 0;
      nextRunAt = clock.instant().plus(fallbackDelay());

    } finally {
      if (nextRunAt == null) {
        // Success path: follow provider's normal schedule.
        Instant now = clock.instant();
        Duration delay = resolveNextDelay(now);
        nextRunAt = now.plus(delay);
      }

      scheduleNextRun(nextRunAt);
      metrics.recordNextRun(nextRunAt);

      Instant finishedAt = clock.instant();
      Duration elapsed = Duration.between(startedAt, finishedAt);

      metrics.recordAttempt(outcome, elapsed);
      if (failureKind != null) {
        metrics.recordFailure(failureKind);
      } else if (result != null) {
        metrics.recordSuccess(result.fetchedAt());
      }

      log.info(
        "rate_scheduler.tick outcome={} fetchedAt={} nextRunAt={} durationMs={}",
        outcome,
        result != null ? result.fetchedAt() : null,
        nextRunAt,
        elapsed.toMillis()
      );
    }
  }

  /**
   * Package-private for tests: given a fixed {@link Clock} and a stubbed
   * repository, every branch (<i>null</i> timestamp, past timestamp, absurd
   * future, DB failure) is testable without sleeping.
   */
  Duration resolveNextDelay(Instant now) {
    try {
      return rateHistoryRepository.findTopByOrderByFetchedAtDesc()
          .map(RateHistory::getNextUpdateAt)
          .map(nextUpdateAt -> Duration.between(now, nextUpdateAt))
          .map(this::clamp)
          .orElseGet(this::fallbackDelay);

    } catch (Exception exception) {
      log.warn("rate_scheduler.next_update_unavailable using fallback={}",
          scheduleProperties.fallbackDelay(), exception);

      return fallbackDelay();
    }
  }

  private Duration clamp(Duration delay) {
    if (delay.compareTo(scheduleProperties.minDelay()) < 0) {
      return scheduleProperties.minDelay();
    }

    if (delay.compareTo(scheduleProperties.maxDelay()) > 0) {
      return scheduleProperties.maxDelay();
    }

    return delay;
  }

  private Duration fallbackDelay() {
    return clamp(scheduleProperties.fallbackDelay());
  }

  /**
   * Never let a rejected schedule escape: during shutdown the executor refuses
   * new tasks, and an exception thrown from {@code finally} would replace the
   * failure that caused it. A rejected schedule means the container is going
   * down, so there is no successor to place.
   */
  private void scheduleNextRun(Instant runAt) {
    try {
      taskScheduler.schedule(this::tick, runAt);
    } catch (TaskRejectedException exception) {
      log.warn("rate_scheduler.rejected runAt={} (shutting down?)", runAt, exception);
    }
  }
}
