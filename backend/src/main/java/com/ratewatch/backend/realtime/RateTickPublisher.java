package com.ratewatch.backend.realtime;

import com.ratewatch.backend.cache.LatestRate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;

/**
 * US-06: write the minimal trigger row to Supabase so the dashboard updates
 * live.
 *
 * <p>One sentence: <b>"tell Supabase 'the latest rate is now X', and if that
 * fails, log it and carry on."</b> Nothing upstream may fail because of this
 * class — AGENTS.md §4: "If it's unreachable, the backend keeps working; only
 * the live dashboard update is delayed/missing."
 *
 * <h2>Why there is no retry here</h2>
 *
 * <p>US-03 retries the provider because a failed fetch means no data at all.
 * This is different: the next scheduled tick (an hour away) sends a newer rate
 * and overwrites the row anyway. Retrying now would spend the caller's time to
 * deliver information that is about to become obsolete. The only thing a
 * retry could win is one missed live update.
 *
 * <p>This is the same reasoning that keeps US-05 from retrying Redis. State it
 * in one place so the next person does not "fix" the missing retry.
 *
 * <h2>The row must not accumulate</h2>
 *
 * <p>US-06's scope says the table must not become a second history table. That
 * is enforced by upserting a single row whose id is the constant
 * {@link RateTick#LATEST_ROW_ID}, with the database's primary key as the
 * backstop. The instruction that makes Postgres do the upsert instead of a
 * second INSERT is {@code resolution=merge-duplicates} on the {@code Prefer}
 * header, below.
 *
 * <h2>Why a hand-written constructor</h2>
 *
 * <p>{@code @RequiredArgsConstructor} would be shorter, but this class has a
 * qualified dependency and Lombok does not carry {@link Qualifier} onto the
 * generated constructor. The result compiles and then fails at startup with an
 * ambiguous-dependency error. An explicit constructor makes the qualifier
 * visible where it matters.
 *
 * <h2>The exception boundary (why it is {@code RestClientException})</h2>
 *
 * <p>Every way this call can fail lands under {@link RestClientException}:
 * <ul>
 *   <li>{@link RestClientResponseException} — the server answered 4xx/5xx
 *       (401 bad key, 404 wrong table, 503 Supabase down).</li>
 *   <li>{@code ResourceAccessException} — no answer at all: connect refused,
 *       read timeout.</li>
 *   <li>{@link HttpMessageConversionException} — an answer arrived but the
 *       response body was not the JSON the client expected (typical when a
 *       gateway returns an HTML maintenance page).</li>
 * </ul>
 *
 * <p>Catching the parent once is deliberate: the contract is "must never
 * throw", so the catch should be the widest set of things this call can throw,
 * not an enumeration that a future failure mode can slip past. The three
 * sub-cases are still distinguished in the log, because they need different
 * human responses — a 401 is a wrong key, a timeout is a transient network
 * problem, and neither is fixed by waiting.
 */
@Slf4j
@Component
public class RateTickPublisher {

  private final RestClient supabaseRestClient;
  private final RealtimeProperties realtimeProperties;

  public RateTickPublisher(
      @Qualifier("supabaseRestClient") RestClient supabaseRestClient,
      RealtimeProperties realtimeProperties) {
    this.supabaseRestClient = supabaseRestClient;
    this.realtimeProperties = realtimeProperties;
  }

  /**
   * Pushes the latest rate to Supabase. Never throws.
   *
   * <p>Called from an {@code AFTER_COMMIT} listener: the row is already
   * committed, so an exception escaping here cannot roll anything back — it can
   * only make a successful sync look like a failed tick and send US-03's
   * retry/backoff after a failure that did not happen. Hence the full swallow.
   *
   * @param rate the rate that was just committed to {@code rate_history}
   * @param now  send time; becomes {@code updated_at}
   */
  public void publish(LatestRate rate, Instant now) {
    // The flag is checked here AND in RateTickListener. That is intentional,
    // not an oversight: `enabled` is a kill switch, and a kill switch that only
    // works when called through one particular caller is not a kill switch.
    // The duplicate check is two lines; missing it means a future caller can
    // bypass the switch and start writing to a Supabase project nobody meant to
    // touch.
    if (!realtimeProperties.enabled()) {
      log.debug("rate_realtime.skipped reason=disabled");
      return;
    }

    RateTick row = RateTick.from(rate, now);

    try {
      supabaseRestClient.post()
          .uri(builder -> builder.path("/rest/v1/" + realtimeProperties.table()).build())
          .headers(headers -> {
            // Supabase checks the key twice, at two different layers:
            //   apikey            -> the API gateway decides whether to route.
            //   Authorization     -> PostgREST/RLS decides whether to write.
            // Sending only one yields a bare 401 with no hint about which.
            headers.set("apikey", realtimeProperties.serviceKey());
            headers.setBearerAuth(realtimeProperties.serviceKey());

            // Two independent instructions, comma-separated:
            //   resolution=merge-duplicates -> on primary-key conflict, UPDATE
            //     rather than fail. This is what keeps the table at one row.
            //   return=minimal -> do not send the written row back. We never
            //     read it, and the alternative (return=representation) would
            //     download a row on every tick only to discard it.
            headers.set("Prefer", "resolution=merge-duplicates,return=minimal");
          })
          .contentType(MediaType.APPLICATION_JSON)
          .body(row)
          .retrieve()
          .toBodilessEntity();

      log.info("rate_realtime.sent fetchedAt={} updatedAt={}",
          rate.fetchedAt(), row.updatedAt());

    } catch (RestClientResponseException ex) {
      // The server answered and said no. 401/403 is a configuration bug (wrong
      // key, or the anon key instead of service_role); 4xx/5xx is worth reading.
      // The body is included because PostgREST puts the real reason there
      // ("permission denied for table rate_tick"), which the status alone never
      // shows.
      log.warn("rate_realtime.rejected status={} fetchedAt={} body={}",
          ex.getStatusCode().value(),
          rate.fetchedAt(),
          ex.getResponseBodyAsString(),
          ex);

    } catch (RestClientException ex) {
      // No usable answer: connection refused, read timeout, or a body the
      // client could not parse. Already carried into the message by Spring, so
      // one line plus the stack trace is enough.
      log.warn("rate_realtime.unavailable kind={} fetchedAt={}",
          ex.getClass().getSimpleName(),
          rate.fetchedAt(),
          ex);
    }
  }
}
