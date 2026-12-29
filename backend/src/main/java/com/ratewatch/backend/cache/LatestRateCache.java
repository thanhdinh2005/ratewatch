package com.ratewatch.backend.cache;

import com.ratewatch.backend.config.CacheProperties;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.metrics.RateWatchMetrics;
import com.ratewatch.backend.repository.RateHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * US-05: read-through cache for the newest rate.
 *
 * <p>Read it as one sentence: <b>"answer from Redis if you can, otherwise ask
 * Postgres and leave the answer in Redis for next time."</b> That pattern is
 * cache-aside, and it is the reason nothing in {@code usecase/} changes for
 * this story — writes still go straight to Postgres.
 *
 * <h2>What this class must never do</h2>
 *
 * <ol>
 *   <li><b>Become a dependency.</b> Redis is an optimisation. If it is down,
 *       the answer must still come from Postgres (AGENTS.md §4: "Redis = read
 *       optimization only, never the only copy of data"). A cache that turns
 *       a Redis outage into a failed read is worse than no cache.</li>
 *   <li><b>Cache the absence of data.</b> A cold start has an empty
 *       {@code rate_history}. Storing "nothing" for the TTL would keep the
 *       API answering "no data" for up to an hour after the scheduler wrote
 *       the first row.</li>
 *   <li><b>Refresh the TTL on read.</b> A sliding expiration never expires
 *       while the dashboard is open, which converts "at most TTL of
 *       staleness" into "unbounded staleness".</li>
 * </ol>
 *
 * <p>Serialization lives in {@code config/RedisConfig} — this class deals in
 * {@link LatestRate}, never in bytes.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LatestRateCache {

  private final RedisTemplate<String, LatestRate> latestRateRedisTemplate;
  private final RateHistoryRepository rateHistoryRepository;
  private final CacheProperties cacheProperties;
  private final RateWatchMetrics metrics;

  /**
   * The newest known rate, from Redis when possible.
   *
   * <p>Tier C (§2a/§2g): this method is the whole story — the read-through
   * decision, the failure handling, and the write-back are one algorithm, so
   * it is yours to write. The body below is a compile-able placeholder.
   *
   * <h3>Decisions this signature has already made for you</h3>
   * <ul>
   *   <li>{@code Optional} rather than {@code null} or an exception: "the
   *       provider has never answered yet" is a legitimate empty state, not
   *       an error. It is the same vocabulary {@code SyncResult} uses.</li>
   *   <li>No parameters. One key, one value ({@code CacheProperties.key()});
   *       per-currency fan-out is out of scope.</li>
   * </ul>
   *
   * <h3>TODOs — the decisions that remain</h3>
   * <ul>
   *   <li>TODO(you): what exception type do you catch around the Redis calls?
   *       {@code RedisConnectionFailureException} alone is too narrow —
   *       serialization failures and timeouts arrive as other
   *       {@code DataAccessException} subtypes, and a {@code class cast} style
   *       failure arrives as neither. Decide the boundary and say why in a
   *       comment.</li>
   *   <li>TODO(you): when Postgres returns a row but the Redis write fails,
   *       does the caller still get the rate? (It must — that is invariant 1.
   *       The interesting part is where the try/catch goes so the write
   *       failure cannot discard a value you already have.)</li>
   *   <li>TODO(you): if the <em>Postgres</em> read fails, does this return
   *       empty or propagate? These are different promises and US-07 will
   *       map them to different HTTP statuses. Pick one deliberately.</li>
   *   <li>TODO(you): log fields. One line on miss-filled, one on
   *       redis-unavailable. {@code fetchedAt} belongs in both — it is the
   *       only field that tells you <em>which</em> rate you just served.</li>
   * </ul>
   */
  public Optional<LatestRate> getLatest() {
    LatestRate cacheRate;

    RateHistory history;

    try {
      cacheRate = latestRateRedisTemplate.opsForValue()
        .get(cacheProperties.key());

      if (cacheRate != null) {
        metrics.recordCacheLookup("hit");
        log.debug(
          "rate_cache.hit key={} fetchedAt={}",
          cacheProperties.key(),
          cacheRate.fetchedAt());
      }
    } catch (DataAccessException e) {
      // Last arg is Throwable, doesn't need {}
      log.warn(
        "rate_cache.unavailable key={}",
        cacheProperties.key(),
        e);
      metrics.recordCacheLookup("redis_unavailable");

      history = rateHistoryRepository.findTopByOrderByFetchedAtDesc()
        .orElse(null);
      if (history == null) {
        return Optional.empty();
      }
      return Optional.of(LatestRate.from(history));
    } catch (SerializationException e) {
      // No action= yet: the eviction has not been attempted, and a log line
      // must not claim something that has not happened. It is added on the
      // line that reports the outcome below.
      log.warn(
        "rate_cache.deserialization_failed key={}",
        cacheProperties.key(),
        e);
      metrics.recordCacheLookup("deserialization_failed");

      try {
        latestRateRedisTemplate.delete(cacheProperties.key());
        log.warn(
          "rate_cache.evicted key={} reason=deserialization_failed",
          cacheProperties.key());
      } catch (DataAccessException ex) {
        // THIS line used to log `e` (the outer SerializationException) instead
        // of `ex` (the delete failure), so the stack trace pointed at the
        // wrong exception entirely. Delete failing also means the poison key
        // is still there, which is materially worse than not evicting.
        log.warn(
          "rate_cache.evict_failed key={}",
          cacheProperties.key(),
          ex);
      }
      history = rateHistoryRepository.findTopByOrderByFetchedAtDesc()
        .orElse(null);
      if (history == null) {
        log.info("rate_cache.empty key={}", cacheProperties.key());
        return Optional.empty();
      }
      return Optional.of(LatestRate.from(history));
    }

    if (cacheRate == null) {
      history = rateHistoryRepository.findTopByOrderByFetchedAtDesc()
        .orElse(null);

      if (history == null) {
        // Cold start. Worth a line: without it, "both tiers are empty" is
        // indistinguishable from a bug that returns empty, and this is the
        // first thing to check when a fresh deploy shows no data.
        metrics.recordCacheLookup("empty");
        log.info("rate_cache.empty key={}", cacheProperties.key());
        return Optional.empty();
      } else {
        metrics.recordCacheLookup("miss");
        LatestRate newRate = LatestRate.from(history);

        try {
          latestRateRedisTemplate.opsForValue().set(
            cacheProperties.key(),
            newRate,
            cacheProperties.ttl());

          // Inside the try, not after it: this line asserts "the cache was
          // filled", and when set() throws that statement is false. Logging
          // it unconditionally would report a fill that did not happen.
          log.info(
            "rate_cache.filled key={} fetchedAt={} ttl={}",
            cacheProperties.key(),
            newRate.fetchedAt(),
            cacheProperties.ttl());
        } catch (DataAccessException ex) {
          log.warn(
            "rate_cache.fill_failed key={}",
            cacheProperties.key(),
            ex);
        }

        return Optional.of(newRate);
      }
    } else {
      return Optional.of(cacheRate);
    }
  }
}
