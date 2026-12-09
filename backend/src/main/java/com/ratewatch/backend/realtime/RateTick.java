package com.ratewatch.backend.realtime;

import com.ratewatch.backend.cache.LatestRate;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The one row US-06 writes to Supabase: the latest rate, and nothing else.
 *
 * <p>Same shape as {@link LatestRate} on purpose. The dashboard shows exactly
 * what the cached read shows, so a difference between the two would be a bug
 * in the story, not a feature.
 *
 * <p>Field names are snake_case to match the Postgres column names, so no
 * per-field {@code @JsonProperty} mapping is needed and a typo fails against
 * the real API rather than silently posting a field Supabase ignores.
 *
 * <p>{@code updatedAt} is set by the sender, not by the database default:
 * PostgREST would otherwise only stamp it on INSERT, and this row is
 * UPDATEd on every tick after the first. A column that stops moving after the
 * first write is worse than no column.
 */
public record RateTick(
    String id,
    BigDecimal usdToVnd,
    BigDecimal eurToVnd,
    Instant fetchedAt,
    Instant updatedAt
) {

  /**
   * The fixed primary key. One row forever: the table must not accumulate
   * history (US-06), so the row is identified by a constant and every write is
   * an upsert of the same row.
   *
   * <p>This is only half the guarantee. The other half is the database:
   * {@code id text primary key ... check (id = 'latest')}. The constant here
   * could be changed by a bug; the primary key could not be beaten.
   */
  public static final String LATEST_ROW_ID = "latest";

  /**
   * Builds the row from the value that was just persisted.
   *
   * @param rate the rate committed to {@code rate_history}
   * @param now  when this notification is being sent — distinct from
   *             {@code rate#fetchedAt()}, which is when the PROVIDER last
   *             updated. Keeping both makes "the provider is stale" and "our
   *             dashboard is stale" distinguishable after an incident.
   */
  public static RateTick from(LatestRate rate, Instant now) {
    return new RateTick(
        LATEST_ROW_ID,
        rate.usdToVnd(),
        rate.eurToVnd(),
        rate.fetchedAt(),
        now
    );
  }
}
