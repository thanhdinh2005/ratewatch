package com.ratewatch.backend.api;

import com.jayway.jsonpath.JsonPath;
import com.ratewatch.backend.TestcontainersConfiguration;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.repository.RateHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP contract of {@code GET /rates/history}, one test per case of the APIdog
 * folder B. Runs against a real Postgres Testcontainer, so every assertion here
 * is about the HTTP surface and the paging semantics, not about the SQL.
 *
 * <p>Response shape matters: unlike {@code /rates/latest} (which is wrapped in
 * {@code AppResponse}), history returns {@code PageResponse} at the TOP level —
 * {@code content/pageNo/pageSize/totalElements/totalPages/first/last/empty} and
 * no {@code success}/{@code data}. That asymmetry is what broke the first APIdog
 * run, so it is pinned down by {@link #everyRowExposesExactlyTheThreeContractFields()}.
 *
 * <p>Rows are seeded directly through the repository on purpose: the scheduler
 * is disabled by {@code application-test.yaml}, and a test of the read contract
 * must not depend on a network call.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RateHistoryApiIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-12-01T00:00:00Z");
  private static final long ONE_DAY = 86_400L;

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private RateHistoryRepository rateHistoryRepository;

  @BeforeEach
  void reset() {
    rateHistoryRepository.deleteAll();
  }

  @Test
  void defaultsReturnFirstPageNewestFirst() throws Exception {
    for (int i = 0; i < 12; i++) {
      insert(BASE.plusSeconds(i * ONE_DAY), 25_000 + i);
    }

    String body = mockMvc.perform(get("/rates/history"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.pageNo").value(0))
      .andExpect(jsonPath("$.pageSize").value(10))
      .andExpect(jsonPath("$.content.length()").value(10))
      .andExpect(jsonPath("$.totalElements").value(12))
      .andExpect(jsonPath("$.totalPages").value(2))
      .andExpect(jsonPath("$.first").value(true))
      .andExpect(jsonPath("$.last").value(false))
      .andExpect(jsonPath("$.empty").value(false))
      .andReturn().getResponse().getContentAsString();

    List<String> fetchedAt = JsonPath.read(body, "$.content[*].fetchedAt");
    assertThat(fetchedAt)
      .hasSize(10)
      .isSortedAccordingTo(Comparator.reverseOrder())
      .first().isEqualTo(BASE.plusSeconds(11 * ONE_DAY).toString());
  }

  @Test
  void secondPageReturnsOnlyTheRemainingRows() throws Exception {
    for (int i = 0; i < 12; i++) {
      insert(BASE.plusSeconds(i * ONE_DAY), 25_000 + i);
    }

    mockMvc.perform(get("/rates/history").param("pageNo", "1").param("pageSize", "10"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.pageNo").value(1))
      .andExpect(jsonPath("$.content.length()").value(2))
      .andExpect(jsonPath("$.first").value(false))
      .andExpect(jsonPath("$.last").value(true))
      .andExpect(jsonPath("$.content[0].fetchedAt").value(BASE.plusSeconds(ONE_DAY).toString()))
      .andExpect(jsonPath("$.content[1].fetchedAt").value(BASE.toString()));
  }

  @Test
  void everyRowExposesExactlyTheThreeContractFields() throws Exception {
    insert(BASE, 25_000);

    String body = mockMvc.perform(get("/rates/history"))
      .andExpect(status().isOk())
      .andReturn().getResponse().getContentAsString();

    Map<String, Object> row = JsonPath.read(body, "$.content[0]");
    assertThat(row.keySet())
      .as("RateHistoryResponse must stay {usdToVnd, eurToVnd, fetchedAt}")
      .containsExactlyInAnyOrder("usdToVnd", "eurToVnd", "fetchedAt");
  }

  @Test
  void historyFirstRowMatchesTheLatestEndpoint() throws Exception {
    insert(BASE, 25_000);
    insert(BASE.plusSeconds(ONE_DAY), 26_000);

    String latest = mockMvc.perform(get("/rates/latest"))
      .andExpect(status().isOk())
      .andReturn().getResponse().getContentAsString();

    String history = mockMvc.perform(get("/rates/history").param("pageSize", "1"))
      .andExpect(status().isOk())
      .andReturn().getResponse().getContentAsString();

    String latestFetchedAt = JsonPath.read(latest, "$.data.fetchedAt");
    String historyFetchedAt = JsonPath.read(history, "$.content[0].fetchedAt");
    Double latestUsd = JsonPath.read(latest, "$.data.usdToVnd");
    Double historyUsd = JsonPath.read(history, "$.content[0].usdToVnd");

    assertThat(latestFetchedAt).isEqualTo(historyFetchedAt);
    assertThat(latestUsd)
      .as("cache read path and Postgres must expose the same number")
      .isEqualTo(historyUsd);
  }

  @Test
  void emptyTableReturnsEmptyPageWithZeroPages() throws Exception {
    mockMvc.perform(get("/rates/history"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.content.length()").value(0))
      .andExpect(jsonPath("$.totalElements").value(0))
      .andExpect(jsonPath("$.totalPages").value(0))
      .andExpect(jsonPath("$.first").value(true))
      .andExpect(jsonPath("$.last").value(true))
      .andExpect(jsonPath("$.empty").value(true));
  }

  @ParameterizedTest(name = "{0}={1} -> 400 {2}")
  @CsvSource({
    "pageSize, 101, RW-INVALID-PAGINATION",
    "pageSize,   0, RW-INVALID-PAGINATION",
    "pageNo,    -1, RW-INVALID-PAGINATION"
  })
  void rejectsOutOfRangePagination(String param, String value, String code) throws Exception {
    mockMvc.perform(get("/rates/history").param(param, value))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value(code))
      .andExpect(jsonPath("$.path", endsWith("/rates/history")));
  }

  @Test
  void rejectsUnknownSortField() throws Exception {
    mockMvc.perform(get("/rates/history").param("sortBy", "id"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-SORT-FIELD"));
  }

  @Test
  void acceptsCreatedAtAsSortField() throws Exception {
    insert(BASE, 25_000);

    mockMvc.perform(get("/rates/history")
        .param("sortBy", "createdAt")
        .param("sortDir", "ASC"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.content.length()").value(1));
  }

  @Test
  void rejectsMalformedPageNumberAsInvalidRequest() throws Exception {
    mockMvc.perform(get("/rates/history").param("pageNo", "abc"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-REQUEST"));
  }

  /**
   * {@code Sort.Direction} is bound before the use case runs, so a bad value
   * never reaches {@code GetRateHistoryUseCase} and {@code RW-INVALID-SORT-DIRECTION}
   * cannot be produced over HTTP today. Pinning the observed code keeps the
   * decision explicit: either accept it, or move the parse into the use case.
   */
  @Test
  void rejectsUnknownSortDirectionAsInvalidRequest() throws Exception {
    mockMvc.perform(get("/rates/history").param("sortDir", "SIDEWAYS"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-REQUEST"));
  }

  @Test
  void rejectsInvertedDateRange() throws Exception {
    mockMvc.perform(get("/rates/history")
        .param("from", BASE.plusSeconds(ONE_DAY).toString())
        .param("to", BASE.toString()))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-DATE-RANGE"));
  }

  @Test
  void dateRangeIsInclusiveOnBothEnds() throws Exception {
    insert(BASE, 25_000);
    insert(BASE.plusSeconds(ONE_DAY), 25_001);
    insert(BASE.plusSeconds(2 * ONE_DAY), 25_002);

    mockMvc.perform(get("/rates/history")
        .param("from", BASE.toString())
        .param("to", BASE.plusSeconds(2 * ONE_DAY).toString()))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.totalElements").value(3));

    mockMvc.perform(get("/rates/history")
        .param("from", BASE.plusSeconds(ONE_DAY).toString())
        .param("to", BASE.plusSeconds(ONE_DAY).toString()))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.totalElements").value(1))
      .andExpect(jsonPath("$.content[0].fetchedAt").value(BASE.plusSeconds(ONE_DAY).toString()));
  }

  private void insert(Instant fetchedAt, long usdToVnd) {
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      BigDecimal.valueOf(usdToVnd),
      BigDecimal.ONE,
      fetchedAt,
      null
    ));
  }
}
