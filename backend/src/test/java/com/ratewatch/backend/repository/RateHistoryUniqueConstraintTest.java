package com.ratewatch.backend.repository;

import com.ratewatch.backend.TestcontainersConfiguration;
import com.ratewatch.backend.entity.RateHistory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The test that makes US-04's real claim true: the database, not the
 * application, refuses a second row for the same source update.
 *
 * <p>Why this cannot be a unit test: {@code FetchRateUseCaseTest} stubs the
 * repository, so {@code existsByFetchedAt} answers whatever the stub says and
 * the unique constraint never exists. Only a real Postgres can show that
 * {@code UNIQUE (fetched_at)} fires, and that the failure arrives as
 * {@link DataIntegrityViolationException}.
 *
 * <p>Requires Docker: {@link TestcontainersConfiguration} starts
 * {@code postgres:17}. Flyway creates the schema, so this test also proves the
 * migration and the entity agree.
 *
 * <p>Each test uses its own {@code fetched_at} values: the tests are not
 * transactional, so a committed row is visible to the next test in the same
 * context.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RateHistoryUniqueConstraintTest {

  @Autowired
  private RateHistoryRepository rateHistoryRepository;

  @Test
  void rejectsASecondRowForTheSameSourceUpdate() {
    Instant fetchedAt = Instant.parse("2026-12-03T00:17:02Z");

    rateHistoryRepository.saveAndFlush(history(fetchedAt));

    // saveAndFlush forces the INSERT now; without the flush the violation
    // would surface at commit and be much harder to attribute.
    DataIntegrityViolationException thrown = assertThrows(
        DataIntegrityViolationException.class,
        () -> rateHistoryRepository.saveAndFlush(history(fetchedAt)));

    assertThat(thrown.getMessage()).containsIgnoringCase("fetched_at");
  }

  @Test
  void acceptsADifferentSourceUpdate() {
    Instant first = Instant.parse("2026-12-04T00:17:02Z");
    Instant second = first.plusSeconds(86_400);

    rateHistoryRepository.saveAndFlush(history(first));
    rateHistoryRepository.saveAndFlush(history(second));

    assertThat(rateHistoryRepository.existsByFetchedAt(first)).isTrue();
    assertThat(rateHistoryRepository.existsByFetchedAt(second)).isTrue();
  }

  @Test
  void theCheapCheckSeesTheStoredRow() {
    //the previous tests commit their rows, so this timestamp must not collide with theirs.
    Instant fetchedAt = Instant.parse("2026-12-07T00:17:02Z");

    assertThat(rateHistoryRepository.existsByFetchedAt(fetchedAt)).isFalse();

    rateHistoryRepository.saveAndFlush(history(fetchedAt));

    // This is exactly what FetchRateUseCase asks before saving: the happy-path
    // skip depends on this answer being true.
    assertThat(rateHistoryRepository.existsByFetchedAt(fetchedAt)).isTrue();
  }

  private static RateHistory history(Instant fetchedAt) {
    return RateHistory.create(
        new BigDecimal("25779.206142"),
        new BigDecimal("0.911134"),
        fetchedAt,
        fetchedAt.plusSeconds(86_400));
  }
}
