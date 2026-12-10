package com.ratewatch.backend.realtime;

import com.ratewatch.backend.cache.LatestRate;
import com.ratewatch.backend.usecase.RatePersisted;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The listener's two jobs: honour the {@code enabled} flag, and never let a
 * Supabase failure escape into the transaction machinery.
 *
 * <p>Why the second one needs its own test: this runs in
 * {@code AFTER_COMMIT}, where the row is already durable. An exception here
 * cannot roll anything back — but it propagates out of {@code commit()} into
 * whoever called the transactional method, so a perfectly good sync would be
 * reported as a failed tick and the scheduler would start its retry/backoff for
 * a failure that did not happen.
 *
 * <p>What this class cannot prove: that Spring actually defers the call until
 * after commit. That is annotation behaviour, not method behaviour — see the
 * note at the bottom for how to check it.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RateTickListenerTest {

  private static final Instant FETCHED_AT = Instant.parse("2026-12-08T00:02:31Z");

  @Mock
  private RateTickPublisher rateTickPublisher;

  private static LatestRate rate() {
    return new LatestRate(
        new BigDecimal("26002.5260"),
        new BigDecimal("28254.5247"),
        FETCHED_AT,
        FETCHED_AT.plus(Duration.ofHours(24)));
  }

  private static RatePersisted event() {
    return new RatePersisted(rate());
  }

  private RateTickListener listenerWith(boolean enabled) {
    return new RateTickListener(rateTickPublisher,
        new RealtimeProperties(enabled, "https://demo.supabase.co", "key", "rate_tick"));
  }

  @BeforeEach
  void setUp() {
    // The publisher is the collaborator, not the subject. Its own behaviour is
    // covered by RateTickPublisherTest.
  }

  // -------------------------------------------------------------------- tests

  @Test
  void publishesTheCommittedRateWhenEnabled() {
    listenerWith(true).onRatePersisted(event());

    ArgumentCaptor<LatestRate> sent = ArgumentCaptor.forClass(LatestRate.class);
    verify(rateTickPublisher).publish(sent.capture(), any(Instant.class));

    assertThat(sent.getValue().fetchedAt())
        .as("the listener must forward the rate it was given, not fetch another")
        .isEqualTo(FETCHED_AT);
  }

  /**
   * The stamp is "when we told Supabase", which must be later than or equal to
   * the provider's own update time. Reading it off the rate instead would make
   * the two columns identical and destroy the ability to tell provider
   * staleness from dashboard staleness.
   */
  @Test
  void stampsTheSendTimeNotTheProviderTime() {
    Instant before = Instant.now();
    listenerWith(true).onRatePersisted(event());

    ArgumentCaptor<Instant> stamped = ArgumentCaptor.forClass(Instant.class);
    verify(rateTickPublisher).publish(any(LatestRate.class), stamped.capture());

    assertThat(stamped.getValue())
        .as("updated_at is our clock, not the provider's fetched_at")
        .isAfterOrEqualTo(before)
        .isAfter(FETCHED_AT);
  }

  /**
   * Disabled is a supported mode (tests, and any deploy before the Supabase
   * project exists), not an error. No request, no warning storm.
   */
  @Test
  void doesNothingWhenDisabled() {
    listenerWith(false).onRatePersisted(event());

    verify(rateTickPublisher, never()).publish(any(), any());
  }

  /**
   * The load-bearing test. If this fails, a Supabase outage turns every
   * successful sync into a failed tick, and US-03's retry/backoff starts
   * hammering the rate provider for a reason that has nothing to do with it.
   */
  @Test
  void swallowsAPublisherFailureInsteadOfFailingTheCommittedSync() {
    willThrow(new IllegalStateException("supabase exploded"))
        .given(rateTickPublisher).publish(any(LatestRate.class), any(Instant.class));

    assertThatCode(() -> listenerWith(true).onRatePersisted(event()))
        .as("AFTER_COMMIT cannot roll back, so throwing here only corrupts the caller's view")
        .doesNotThrowAnyException();
  }

  /**
   * A disabled listener must not even look at the payload — belt and braces
   * that the flag is checked before any work happens.
   */
  @Test
  void checksTheFlagBeforeTouchingThePublisher() {
    RatePersisted nullRateEvent = new RatePersisted(null);

    assertThatCode(() -> listenerWith(false).onRatePersisted(nullRateEvent))
        .as("disabled must short-circuit before dereferencing anything")
        .doesNotThrowAnyException();

    verify(rateTickPublisher, never()).publish(any(), any());
  }

  /*
   * Not covered here, deliberately: that @TransactionalEventListener actually
   * delays the call until after commit. Asserting that needs a real
   * transaction, and the honest test is an integration one that reads the row
   * before and after commit. Two facts to keep in mind instead:
   *
   *   - The event only fires when a transaction is active. FetchRateUseCase is
   *     @Transactional, so it does. If that annotation ever goes away, this
   *     listener goes silent with no error.
   *   - fallbackExecution is left false. Flipping it to true would make the
   *     listener run even without a transaction — which "fixes" the silent-drop
   *     case but reopens the announce-before-commit hole.
   */
}
