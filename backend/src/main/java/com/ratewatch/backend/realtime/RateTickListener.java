package com.ratewatch.backend.realtime;

import com.ratewatch.backend.usecase.RatePersisted;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Optional;

/**
 * Turns "a rate was committed" into "tell Supabase", but only after the
 * transaction that committed it has finished.
 *
 * <p>{@link TransactionPhase#AFTER_COMMIT} is the whole point of this class.
 * The alternatives and why they are wrong:
 *
 * <ul>
 *   <li><b>No annotation</b> (plain {@code @EventListener}): runs inside
 *       {@code save()}, before commit. The dashboard would be told about a
 *       rate that might still roll back, and the HTTP call would hold the
 *       Postgres connection.</li>
 *   <li><b>BEFORE_COMMIT</b>: still holds the connection, and a failure here
 *       can still roll back a rate that was perfectly good. Never let a
 *       notification veto the data.</li>
 *   <li><b>Called directly from the use case</b>: same connection problem,
 *       and it couples writing data to announcing it.</li>
 * </ul>
 *
 * <h2>The two traps of AFTER_COMMIT</h2>
 *
 * <ol>
 *   <li><b>Exceptions still reach the caller.</b> The transaction has already
 *       committed, so nothing can be rolled back — but the exception propagates
 *       out of {@code commit()} into whoever called the transactional method.
 *       A working rate would be reported as a failed tick. Hence the catch:
 *       {@link RateTickPublisher#publish} must not throw, and this listener
 *       does not rely on that promise alone.</li>
 *   <li><b>No transaction, no event.</b> {@code @TransactionalEventListener}
 *       only fires when a transaction is active; with none, Spring drops the
 *       event <em>silently</em>. {@code fallbackExecution} is deliberately left
 *       at its default ({@code false}) because {@code FetchRateUseCase} is
 *       {@code @Transactional}. If that ever stops being true, this listener
 *       goes quiet and the only symptom is "the dashboard stopped updating" —
 *       so the flag is a decision to revisit, not a default to flip now.</li>
 * </ol>
 *
 * <p>TODO(you): the listener currently does the safe thing twice — it trusts
 * {@code publish()} to swallow AND wraps it again. Decide whether that
 * belt-and-braces is justified or whether one of the two is redundant, and
 * write the reasoning down. Removing the wrong one leaves a path where a
 * Supabase outage fails a successful sync.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateTickListener {

  private final RateTickPublisher rateTickPublisher;
  private final RealtimeProperties realtimeProperties;

  /**
   * TODO(you): what instant is "now" here, and where should it come from?
   *
   * <p>{@link java.time.Instant#now()} works, but the scheduler and the sync
   * use case already receive a {@link java.time.Clock} bean precisely so that
   * time is injectable. Decide whether this class takes the same {@code Clock}
   * or calls {@code now()} directly, and why. One sentence is enough.
   */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onRatePersisted(RatePersisted event) {
    if (!realtimeProperties.enabled()) {
      // Not a warning: running without Supabase is a supported configuration
      // (tests, local dev, and any deploy before the project exists).
      log.debug("rate_realtime.disabled");
      return;
    }

    try {
      rateTickPublisher.publish(event.rate(), java.time.Instant.now());
      log.info("rate_realtime.sent fetchedAt={}", event.rate().fetchedAt());
    } catch (RuntimeException e) {
      // TODO(you): decide the level and the fields. This fires when Supabase
      // is down or misconfigured — the rate itself is already safe in
      // Postgres, so the system degraded rather than failed. Say so in the
      // event name so nobody goes hunting for lost data.
      log.warn("rate_realtime.failed fetchedAt={}", event.rate().fetchedAt(), e);
    }
  }
}
