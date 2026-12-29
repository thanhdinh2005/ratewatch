package com.ratewatch.backend.cache;

import com.ratewatch.backend.config.CacheProperties;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.metrics.RateWatchMetrics;
import com.ratewatch.backend.repository.RateHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The behavioural spec of US-05, with Redis and Postgres both mocked.
 *
 * <p>These tests are the contract; the implementation is yours. They encode the
 * three invariants in {@link LatestRateCache}'s javadoc and nothing else — no
 * policy about what happens when <em>Postgres</em> fails, because that is a
 * decision this class deliberately leaves open (see the TODO in the cache).
 *
 * <p><b>Assumption these tests make:</b> the implementation talks to Redis
 * through {@code redisTemplate.opsForValue()}, which is the canonical
 * {@code RedisTemplate} API for a single key/value. If you choose a different
 * entry point ({@code template.execute}, {@code hasKey} first, a
 * {@code StringRedisTemplate}), update the stubs here rather than bending the
 * implementation to satisfy a mock. A test that dictates the wrong API is
 * worse than no test.
 *
 * <p>What this class cannot prove: that the value survives the serializer, and
 * that the TTL is actually set in Redis. Both need a real server —
 * {@code LatestRateCacheIntegrationTest} owns them.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LatestRateCacheTest {

  private static final String KEY = "rate:latest";

  /**
   * Deliberately NOT one hour — and not "a nice round number".
   *
   * <p>The first version of this test used {@code Duration.ofHours(1)}, which
   * is exactly the value a hardcoded {@code Duration.ofHours(1)} in the
   * implementation would use. The test passed while the configured TTL was
   * never read at all: the assertion compared the bug to itself.
   *
   * <p>13 minutes is chosen so that no plausible hardcoded constant (1h, 26h,
   * 5m) can satisfy the assertion by coincidence. A test that pins a value
   * must use a value the implementation could not have guessed.
   */
  private static final Duration TTL = Duration.ofMinutes(13);

  private static final Instant FETCHED_AT = Instant.parse("2026-12-05T00:17:02Z");

  @Mock
  private RedisTemplate<String, LatestRate> redisTemplate;

  @Mock
  private ValueOperations<String, LatestRate> valueOps;

  @Mock
  private RateHistoryRepository rateHistoryRepository;

  @Mock
  private RateWatchMetrics metrics;

  private LatestRateCache cache;

  @BeforeEach
  void setUp() {
    // LENIENT on purpose: a test whose path never reaches Redis must not fail
    // because this stub went unused, and a test that takes the Redis-down path
    // replaces these stubs with willThrow(). Strictness here would report on
    // the fixture, not on the behaviour under test.
    given(redisTemplate.opsForValue()).willReturn(valueOps);
    cache = new LatestRateCache(redisTemplate, rateHistoryRepository,
        new CacheProperties(KEY, TTL), metrics);
  }

  // ------------------------------------------------------------------ helpers

  private static LatestRate cached() {
    return new LatestRate(
        new BigDecimal("25779.2061"),
        new BigDecimal("28293.5399"),
        FETCHED_AT,
        FETCHED_AT.plus(Duration.ofDays(1)));
  }

  private static RateHistory persisted() {
    return RateHistory.create(
        new BigDecimal("25779.206142"),
        new BigDecimal("0.911134"),
        FETCHED_AT,
        FETCHED_AT.plus(Duration.ofDays(1)));
  }

  // -------------------------------------------------------------------- tests

  @Test
  void servesACacheHitWithoutTouchingPostgres() {
    given(valueOps.get(KEY)).willReturn(cached());

    Optional<LatestRate> result = cache.getLatest();

    assertThat(result).contains(cached());
    verify(rateHistoryRepository, never()).findTopByOrderByFetchedAtDesc();
  }

  /**
   * Invariant 3: the TTL must not slide. A hit is a pure read — no re-SET, no
   * EXPIRE. Otherwise a dashboard polling every few seconds keeps the entry
   * alive forever and "at most one TTL of staleness" becomes "unbounded".
   */
  @Test
  void aCacheHitDoesNotRefreshTheTtl() {
    given(valueOps.get(KEY)).willReturn(cached());

    cache.getLatest();

    verify(valueOps, never()).set(eq(KEY), any(LatestRate.class), any(Duration.class));
    verify(redisTemplate, never()).expire(eq(KEY), any(Duration.class));
  }

  @Test
  void aMissReadsPostgresAndFillsTheCacheWithTheConfiguredTtl() {
    given(valueOps.get(KEY)).willReturn(null);
    given(rateHistoryRepository.findTopByOrderByFetchedAtDesc())
        .willReturn(Optional.of(persisted()));

    Optional<LatestRate> result = cache.getLatest();

    assertThat(result).contains(cached());

    // The TTL value is asserted from configuration, not hardcoded: a cache
    // entry that never expires is indistinguishable from a correct one until
    // the first provider update is missed.
    verify(valueOps).set(KEY, cached(), TTL);
  }

  /**
   * Invariant 2: never cache the absence of data. A cold start has an empty
   * table; storing "nothing" for the full TTL would keep answering "no data"
   * for an hour after the scheduler wrote the first row.
   */
  @Test
  void doesNotCacheWhenPostgresHasNothing() {
    given(valueOps.get(KEY)).willReturn(null);
    given(rateHistoryRepository.findTopByOrderByFetchedAtDesc())
        .willReturn(Optional.empty());

    assertThat(cache.getLatest()).isEmpty();

    verify(valueOps, never()).set(eq(KEY), any(LatestRate.class), any(Duration.class));
  }

  /**
   * Invariant 1, the one that matters operationally: a dead Redis degrades the
   * read, it does not fail it. Both the read and the write-back are broken
   * here, and the caller must still receive the rate.
   */
  @Test
  void stillAnswersFromPostgresWhenRedisIsUnavailable() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(valueOps).get(KEY);
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(valueOps).set(eq(KEY), any(LatestRate.class), any(Duration.class));
    given(rateHistoryRepository.findTopByOrderByFetchedAtDesc())
        .willReturn(Optional.of(persisted()));

    Optional<LatestRate> result = cache.getLatest();

    assertThat(result)
        .as("Redis is an optimisation; its outage must not remove the ability to answer")
        .contains(cached());
  }
}
