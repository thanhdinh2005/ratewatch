package com.ratewatch.backend.scheduler;

import com.ratewatch.backend.client.RateApiException;
import com.ratewatch.backend.config.RetryPolicy;
import com.ratewatch.backend.config.RetryProperties;
import com.ratewatch.backend.config.ScheduleProperties;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.metrics.RateWatchMetrics;
import com.ratewatch.backend.repository.RateHistoryRepository;
import com.ratewatch.backend.usecase.FetchRateUseCase;
import com.ratewatch.backend.usecase.SyncResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * The scheduler's control flow, driven by hand instead of by a thread pool.
 *
 * <p>Method: {@code bootstrap()} schedules the first tick through the mocked
 * {@link TaskScheduler}; the test captures that {@link Runnable} and runs it on
 * the test thread. Every "scheduled next run" is therefore an assertion on the
 * captured {@link Instant}s — no sleeping, no waiting, fully deterministic
 * because the {@link Clock} is fixed and jitter is zero.
 *
 * <p>The invariant under test is the one in the class javadoc: <b>every tick
 * ends with exactly one scheduled successor, including on failure.</b> A tick
 * that fails and schedules nothing kills ingestion silently until the next
 * deploy.
 */
@ExtendWith(MockitoExtension.class)
class RateFetchSchedulerTest {

  private static final Instant NOW = Instant.parse("2026-12-02T04:00:00Z");

  @Mock
  private FetchRateUseCase fetchRateUseCase;

  @Mock
  private RateHistoryRepository rateHistoryRepository;

  @Mock
  private TaskScheduler taskScheduler;

  @Mock
  private RateWatchMetrics metrics;

  private RateFetchScheduler scheduler;

  @BeforeEach
  void setUp() {
    scheduler = schedulerWith(5);
  }

  // ------------------------------------------------------------------ helpers

  private RateFetchScheduler schedulerWith(int maxAttempts) {
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    ScheduleProperties schedule = new ScheduleProperties(
      true,
      Duration.ofHours(1),   // fallback
      Duration.ofMinutes(1), // min
      Duration.ofHours(24)); // max
    RetryProperties retry = new RetryProperties(
      maxAttempts,
      Duration.ofSeconds(30),
      2.0,
      Duration.ofMinutes(30),
      0.0);                  // no jitter: instants stay exact
    return new RateFetchScheduler(
      fetchRateUseCase,
      rateHistoryRepository,
      taskScheduler,
      clock,
      schedule,
      new RetryPolicy(retry),
      metrics);
  }

  /**
   * Every instant handed to the TaskScheduler so far, in call order.
   */
  private List<Instant> scheduledAt() {
    ArgumentCaptor<Instant> instants = ArgumentCaptor.forClass(Instant.class);
    verify(taskScheduler, atLeastOnce()).schedule(any(Runnable.class), instants.capture());
    return instants.getAllValues();
  }

  /**
   * The task scheduled by call {@code index} (0 is the bootstrap tick).
   */
  private Runnable tickAt(int index) {
    ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);
    verify(taskScheduler, atLeastOnce()).schedule(tasks.capture(), any(Instant.class));
    return tasks.getAllValues().get(index);
  }

  private static RateHistory historyWithNextUpdate(Instant nextUpdateAt) {
    return RateHistory.create(
      new BigDecimal("25779.206142"),
      new BigDecimal("0.911134"),
      NOW,
      nextUpdateAt);
  }

  // -------------------------------------------------------------------- tests

  @Test
  void schedulesTheNextRunAtTheProvidersNextUpdate() {
    given(fetchRateUseCase.execute()).willReturn(SyncResult.saved(NOW));
    given(rateHistoryRepository.findTopByOrderByFetchedAtDesc())
      .willReturn(Optional.of(historyWithNextUpdate(NOW.plus(Duration.ofHours(1)))));

    scheduler.bootstrap();   // schedule #1 at NOW
    tickAt(0).run();         // SAVED -> next run from the DB

    assertThat(scheduledAt()).containsExactly(NOW, NOW.plus(Duration.ofHours(1)));
  }

  @Test
  void schedulesARetryWithBackoffWhenTheFailureIsTransient() {
    given(fetchRateUseCase.execute())
      .willThrow(RateApiException.transport("simulated timeout", new RuntimeException("net")));

    scheduler.bootstrap();
    tickAt(0).run();

    // First attempt, TRANSPORT, jitter 0 -> exactly initialDelay.
    assertThat(scheduledAt()).containsExactly(NOW, NOW.plus(Duration.ofSeconds(30)));
  }

  @Test
  void schedulesAFallbackWhenTheFailureIsPermanent() {
    given(fetchRateUseCase.execute())
      .willThrow(RateApiException.providerRejected("quota-reached"));

    scheduler.bootstrap();
    tickAt(0).run();

    // A permanent failure must not retry, but must not stop the loop either:
    // the next normal tick is the fallback delay.
    assertThat(scheduledAt())
      .as("a permanent failure must still leave one scheduled successor")
      .containsExactly(NOW, NOW.plus(Duration.ofHours(1)));
  }

  @Test
  void returnsToTheNormalScheduleAfterRetriesAreExhausted() {
    scheduler = schedulerWith(1); // one retry allowed, then give up

    given(fetchRateUseCase.execute())
      .willThrow(RateApiException.transport("simulated timeout", new RuntimeException("net")));

    scheduler.bootstrap();
    tickAt(0).run(); // failure 1 -> retry at +30s, counter now 1
    tickAt(1).run(); // failure 2 -> limit reached -> must fall back

    assertThat(scheduledAt())
      .as("exhausted retries must fall back, not stop the scheduler")
      .containsExactly(
        NOW,
        NOW.plus(Duration.ofSeconds(30)),
        NOW.plus(Duration.ofHours(1)));
  }

  @Test
  void resettingAfterASuccessMakesTheNextFailureStartFromTheInitialDelay() {
    given(fetchRateUseCase.execute())
      .willThrow(RateApiException.transport("first", new RuntimeException("net")))
      .willReturn(SyncResult.saved(NOW))
      .willThrow(RateApiException.transport("second", new RuntimeException("net")));
    given(rateHistoryRepository.findTopByOrderByFetchedAtDesc())
      .willReturn(Optional.of(historyWithNextUpdate(NOW.plus(Duration.ofHours(1)))));

    scheduler.bootstrap();
    tickAt(0).run(); // FAILED -> retry at +30s
    tickAt(1).run(); // SAVED  -> next run at +1h, counter reset
    tickAt(2).run(); // FAILED -> back to the initial delay, not 60s

    assertThat(scheduledAt()).last()
      .as("the failure after a success must use the initial delay again")
      .isEqualTo(NOW.plus(Duration.ofSeconds(30)));
  }

  /**
   * US-04, option 1: a duplicate {@code fetched_at} is a no-op, not an incident.
   *
   * <p>Two writers raced: one inserted, the other hit {@code UNIQUE (fetched_at)}
   * and got {@link DataIntegrityViolationException}. Semantically that is the
   * same outcome as the cheap {@code existsByFetchedAt} check — nothing to do —
   * so the loop must fall through to the provider's schedule. Treating it as a
   * failure would retry (or fall back) and log an ERROR for a correct outcome.
   *
   * <p>The expected instant is deliberately 2h while the fallback is 1h, so the
   * assertion proves which branch ran instead of passing for the wrong reason.
   *
   * <p>{@code LENIENT} because before the fix the repository is never consulted:
   * the stub would be "unnecessary" and mask the real assertion with a
   * {@code UnnecessaryStubbingException}. After the fix it is used.
   */
  @Test
  @MockitoSettings(strictness = Strictness.LENIENT)
  void treatsAUniqueViolationAsASkippedSyncInsteadOfAFailure() {
    given(fetchRateUseCase.execute())
      .willThrow(new DataIntegrityViolationException(
        "duplicate key value violates unique constraint \"uq_rate_history_fetched_at\""));
    given(rateHistoryRepository.findTopByOrderByFetchedAtDesc())
      .willReturn(Optional.of(historyWithNextUpdate(NOW.plus(Duration.ofHours(2)))));

    scheduler.bootstrap();
    tickAt(0).run();

    assertThat(scheduledAt())
      .as("a duplicate is a no-op: follow the provider schedule, do not retry, do not fall back")
      .containsExactly(NOW, NOW.plus(Duration.ofHours(2)));
  }
}
