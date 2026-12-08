package com.ratewatch.backend.cache;

import com.ratewatch.backend.entity.RateHistory;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The value US-05 stores in Redis: the newest rate, nothing else.
 *
 * <p>Why a separate record instead of caching {@link RateHistory} directly:
 * an entity carries JPA identity ({@code id}, dirty checking, possibly a
 * lazy proxy) and its serialized form would silently become a second schema
 * you have to migrate. This record is the cache's own contract; if the table
 * changes shape, only {@link #from(RateHistory)} has to follow.
 *
 * <p>It is deliberately <em>not</em> named {@code CachedRate}: what is cached
 * is a fact about the world ("the latest known rate"), and where it currently
 * lives is an implementation detail.
 *
 * <p>{@code nextUpdateAt} is nullable for the same reason as on the entity —
 * US-02 owns the fallback when the provider omits it.
 */
public record LatestRate(
    BigDecimal usdToVnd,
    BigDecimal eurToVnd,
    Instant fetchedAt,
    Instant nextUpdateAt
) {

  /**
   * Projects a persisted row into the cached shape.
   *
   * <p>Reads getters only: no {@code getId()}, so the cached value cannot be
   * mistaken for something that could be saved back.
   */
  public static LatestRate from(RateHistory history) {
    return new LatestRate(
        history.getUsdToVnd(),
        history.getEurToVnd(),
        history.getFetchedAt(),
        history.getNextUpdateAt()
    );
  }
}
