package com.ratewatch.backend.realtime;

import com.ratewatch.backend.cache.LatestRate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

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
 * backstop. Sending a plain INSERT would grow a second, unbounded copy of
 * {@code rate_history} — which is exactly what the scope forbids.
 *
 * <h2>Why a hand-written constructor</h2>
 *
 * <p>{@code @RequiredArgsConstructor} would be shorter, but this class has a
 * qualified dependency and Lombok does not carry {@link Qualifier} onto the
 * generated constructor by default. The result compiles and then fails at
 * startup with an ambiguous-dependency error. An explicit constructor makes the
 * qualifier visible where it matters.
 *
 * <h2>TODOs — the decisions that remain</h2>
 *
 * <ul>
 *   <li>TODO(you): how do you treat the two success statuses? PostgREST answers
 *       201 when the row was created and 200 when it was updated, and with
 *       {@code return=minimal} the body is empty either way. Decide whether
 *       that distinction matters to you, and say why in a comment. (Hint: for
 *       "the table must not accumulate", the first few writes are inserts and
 *       every later one is an update — a log line that cannot tell them apart
 *       hides whether the upsert ever actually updated anything.)</li>
 *   <li>TODO(you): the {@code Prefer} header carries two independent
 *       instructions, separated by a comma: one decides what happens on
 *       conflict, one decides what comes back. Decide both and explain each.</li>
 *   <li>TODO(you): the auth headers. Supabase checks the key twice, in two
 *       different headers, at two different layers (gateway vs database/RLS).
 *       Decide which is which and write it down — sending one of them produces
 *       a bare 401 with nothing in it pointing at the missing one.</li>
 *   <li>TODO(you): where the try/catch goes, and what {@code publish()}
 *       promises its caller. This method is invoked from an AFTER_COMMIT
 *       listener: the transaction has already committed, so an exception here
 *       cannot roll anything back — it can only fail the caller and make a
 *       successful sync look like a failed tick. Decide whether throwing is
 *       ever correct.</li>
 * </ul>
 */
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
   * Pushes the latest rate to Supabase. Must never throw.
   *
   * <p>Tier C (§2a/§2g): the upsert-or-fail policy, the header set, and the
   * log lines are the point of this story, so they are yours.
   *
   * @param rate the rate that was just committed to {@code rate_history}
   * @param now  send time; becomes {@code updated_at}
   */
  public void publish(LatestRate rate, Instant now) {
    throw new UnsupportedOperationException(
        "TODO(you): POST the upsert to {url}/rest/v1/{table}, never throw");
  }
}
