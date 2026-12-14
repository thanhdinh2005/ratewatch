package com.ratewatch.backend.api;

import com.ratewatch.backend.TestcontainersConfiguration;
import com.ratewatch.backend.cache.LatestRate;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.repository.RateHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Instant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * HTTP-level smoke tests for the US-07 read endpoints.
 * Requires Docker for the shared Postgres Testcontainer and a local Redis.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RateApiIntegrationTest {

  private static final String CACHE_KEY = "test:rate:api";
  private static final Instant FETCHED_AT = Instant.parse("2026-12-12T00:00:00Z");
  private static final GenericContainer<?> REDIS =
    new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
      .withExposedPorts(6379);

  static {
    REDIS.start();
  }

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    registry.add("app.cache.key", () -> CACHE_KEY);
  }

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private RateHistoryRepository rateHistoryRepository;

  @Autowired
  private RedisTemplate<String, LatestRate> latestRateRedisTemplate;

  @BeforeEach
  void reset() {
    latestRateRedisTemplate.delete(CACHE_KEY);
    rateHistoryRepository.deleteAll();
  }

  @Test
  void latestReturnsTheMostRecentRate() throws Exception {
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("26075.6401"),
      new BigDecimal("0.9270"),
      FETCHED_AT,
      Instant.parse("2026-12-13T00:00:00Z")
    ));

    mockMvc.perform(get("/rates/latest"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.success").value(true))
      .andExpect(jsonPath("$.data.usdToVnd").value(26075.6401))
      .andExpect(jsonPath("$.data.eurToVnd").value(28129.0616))
      .andExpect(jsonPath("$.data.fetchedAt").value("2026-12-12T00:00:00Z"));
  }

  @Test
  void historyReturnsPageFromPostgresNewestFirst() throws Exception {
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("25000"), new BigDecimal("1.00"),
      Instant.parse("2026-12-10T00:00:00Z"), null
    ));
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("26000"), new BigDecimal("1.00"),
      FETCHED_AT, null
    ));

    mockMvc.perform(get("/rates/history").param("pageNo", "0").param("pageSize", "1"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.content.length()").value(1))
      .andExpect(jsonPath("$.content[0].fetchedAt").value("2026-12-12T00:00:00Z"))
      .andExpect(jsonPath("$.totalElements").value(2))
      .andExpect(jsonPath("$.totalPages").value(2));
  }

  @Test
  void historyRejectsInvalidDateRange() throws Exception {
    mockMvc.perform(get("/rates/history")
        .param("from", "2026-12-12T00:00:00Z")
        .param("to", "2026-12-10T00:00:00Z"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-DATE-RANGE"));
  }

  @Test
  void historyRejectsPageSizeAboveMaximum() throws Exception {
    mockMvc.perform(get("/rates/history").param("pageSize", "101"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-PAGINATION"));
  }

  @Test
  void historyRejectsMalformedPageNumber() throws Exception {
    mockMvc.perform(get("/rates/history").param("pageNo", "abc"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-REQUEST"));
  }

  @Test
  void historyRejectsInvalidSortDirection() throws Exception {
    mockMvc.perform(get("/rates/history").param("sortDir", "SIDEWAYS"))
      .andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("RW-INVALID-REQUEST"));
  }

  @Test
  void latestReturnsMostRecentWhenMultipleRecordsExist() throws Exception {
    Instant older = Instant.parse("2026-12-10T00:00:00Z");
    Instant newer = Instant.parse("2026-12-12T00:00:00Z");

    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("25000"), new BigDecimal("1.00"),
      older, null
    ));
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("26000"), new BigDecimal("1.00"),
      newer, null
    ));

    mockMvc.perform(get("/rates/latest"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.success").value(true))
      .andExpect(jsonPath("$.data.usdToVnd").value(26000))
      .andExpect(jsonPath("$.data.fetchedAt").value("2026-12-12T00:00:00Z"));
  }

  @Test
  void historyFiltersByDateRange() throws Exception {
    Instant day1 = Instant.parse("2026-12-10T00:00:00Z");
    Instant day2 = Instant.parse("2026-12-12T00:00:00Z");
    Instant day3 = Instant.parse("2026-12-14T00:00:00Z");

    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("25000"), new BigDecimal("1.00"),
      day1, null
    ));
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("26000"), new BigDecimal("1.00"),
      day2, null
    ));
    rateHistoryRepository.saveAndFlush(RateHistory.create(
      new BigDecimal("27000"), new BigDecimal("1.00"),
      day3, null
    ));

    mockMvc.perform(get("/rates/history")
        .param("from", "2026-12-11T00:00:00Z")
        .param("to", "2026-12-13T00:00:00Z")
        .param("pageNo", "0")
        .param("pageSize", "10"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.content.length()").value(1))
      .andExpect(jsonPath("$.content[0].fetchedAt").value("2026-12-12T00:00:00Z"))
      .andExpect(jsonPath("$.totalElements").value(1));
  }

  @Test
  void historyReturnsEmptyPageWhenNoData() throws Exception {
    mockMvc.perform(get("/rates/history")
        .param("pageNo", "0")
        .param("pageSize", "10"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.content.length()").value(0))
      .andExpect(jsonPath("$.totalElements").value(0))
      .andExpect(jsonPath("$.totalPages").value(0))
      .andExpect(jsonPath("$.empty").value(true))
      .andExpect(jsonPath("$.first").value(true))
      .andExpect(jsonPath("$.last").value(true));
  }
}
