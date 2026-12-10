package com.ratewatch.backend.realtime;

import com.fasterxml.jackson.annotation.JsonProperty;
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
 * <p>The JSON field names must be snake_case to match the Postgres column
 * names, so each field carries an explicit {@code @JsonProperty}. Record
 * component names are camelCase in Java, and without the annotation Jackson
 * would send {@code usdToVnd} — PostgREST rejects a field that is not a column,
 * so this is the difference between a 400 and a written row.
 *
 * <p>Note the annotation is {@code com.fasterxml.jackson.annotation.JsonProperty}
 * (Jackson 2) even though Boot 4.2 brings Jackson 3 ({@code tools.jackson}).
 * That is correct: Jackson 3 reads the Jackson 2 annotation package, verified
 * against its {@code JacksonAnnotationIntrospector}. Do not "fix" the import.
 *
 * <p>{@code id} needs no annotation — the Java name and the column name are
 * identical.
 *
 * <p>{@code updatedAt} is set by the sender, not by the database default:
 * PostgREST would otherwise only stamp it on INSERT, and this row is
 * UPDATEd on every tick after the first. A column that stops moving after the
 * first write is worse than no column.
 */
public record RateTick(
  String id,

  @JsonProperty("usd_to_vnd")
  BigDecimal usdToVnd,

  @JsonProperty("eur_to_vnd")
  BigDecimal eurToVnd,

  @JsonProperty("fetched_at")
  Instant fetchedAt,

  @JsonProperty("updated_at")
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
