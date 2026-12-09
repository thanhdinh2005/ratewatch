package com.ratewatch.backend.usecase;

import com.ratewatch.backend.client.RateApiClient;
import com.ratewatch.backend.client.RateApiResponse;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.repository.RateHistoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Unit tests for the sync decision: save a new source update, skip one that is
 * already stored, and survive a payload without a next-update timestamp.
 *
 * <p>Two mocks, no Spring context, no Docker — this runs in milliseconds.
 *
 * <p>What this class cannot prove: that a concurrent pair of runs cannot both
 * insert. Only the UNIQUE (fetched_at) constraint in the database can promise
 * that, and it needs an integration test with a real Postgres to demonstrate.
 */
@ExtendWith(MockitoExtension.class)
class FetchRateUseCaseTest {

  private static final long LAST_UPDATE_UNIX = 1795392152L;
  private static final long NEXT_UPDATE_UNIX = 1795479422L;
  private static final Instant FETCHED_AT = Instant.ofEpochSecond(LAST_UPDATE_UNIX);

  @Mock
  private RateHistoryRepository rateHistoryRepository;

  @Mock
  private RateApiClient rateApiClient;

  /**
   * US-06 made this a third constructor argument. Mocking it (rather than
   * letting @InjectMocks leave it null) is what keeps this test about the sync
   * decision instead of about event wiring.
   */
  @Mock
  private ApplicationEventPublisher eventPublisher;

  @InjectMocks
  private FetchRateUseCase useCase;

  private static RateApiResponse payload(Long nextUpdateUnix) {
    return new RateApiResponse(
        "success",
        null,
        "USD",
        LAST_UPDATE_UNIX,
        nextUpdateUnix,
        Map.of(
            "VND", new BigDecimal("25779.206142"),
            "EUR", new BigDecimal("0.911134")));
  }

  @Test
  void savesWhenTheSourceUpdateIsNew() {
    given(rateApiClient.fetchRate()).willReturn(payload(NEXT_UPDATE_UNIX));
    given(rateHistoryRepository.existsByFetchedAt(FETCHED_AT)).willReturn(false);

    SyncResult result = useCase.execute();

    assertThat(result.outcome()).isEqualTo(SyncResult.Outcome.SAVED);
    assertThat(result.fetchedAt()).isEqualTo(FETCHED_AT);

    ArgumentCaptor<RateHistory> saved = ArgumentCaptor.forClass(RateHistory.class);
    verify(rateHistoryRepository).save(saved.capture());

    RateHistory entity = saved.getValue();
    assertThat(entity.getUsdToVnd()).isEqualByComparingTo("25779.2061");
    assertThat(entity.getEurToVnd()).isEqualByComparingTo("28293.5399");
    assertThat(entity.getFetchedAt()).isEqualTo(FETCHED_AT);
    assertThat(entity.getNextUpdateAt()).isEqualTo(Instant.ofEpochSecond(NEXT_UPDATE_UNIX));

    // US-06: a new row must announce itself exactly once, carrying the value
    // that was just written — not the entity, whose session is gone by the
    // time the AFTER_COMMIT listener runs.
    ArgumentCaptor<RatePersisted> event = ArgumentCaptor.forClass(RatePersisted.class);
    verify(eventPublisher).publishEvent(event.capture());
    assertThat(event.getValue().rate().fetchedAt()).isEqualTo(FETCHED_AT);
    assertThat(event.getValue().rate().usdToVnd()).isEqualByComparingTo("25779.2061");
  }

  @Test
  void skipsWhenTheSourceUpdateIsAlreadyStored() {
    given(rateApiClient.fetchRate()).willReturn(payload(NEXT_UPDATE_UNIX));
    given(rateHistoryRepository.existsByFetchedAt(FETCHED_AT)).willReturn(true);

    SyncResult result = useCase.execute();

    assertThat(result.outcome()).isEqualTo(SyncResult.Outcome.SKIPPED);
    assertThat(result.changed()).isFalse();
    verify(rateHistoryRepository, never()).save(any(RateHistory.class));

    // The other half of US-06: nothing was written, so there is nothing to
    // announce. Publishing here would push an unchanged rate to the dashboard
    // and count as a live update that did not happen.
    verify(eventPublisher, never()).publishEvent(any());
  }

  @Test
  void savesWithNullNextUpdateInsteadOfFailing() {
    given(rateApiClient.fetchRate()).willReturn(payload(null));
    given(rateHistoryRepository.existsByFetchedAt(FETCHED_AT)).willReturn(false);

    SyncResult result = useCase.execute();

    assertThat(result.changed()).isTrue();

    ArgumentCaptor<RateHistory> saved = ArgumentCaptor.forClass(RateHistory.class);
    verify(rateHistoryRepository).save(saved.capture());
    assertThat(saved.getValue().getNextUpdateAt()).isNull();
  }
}
