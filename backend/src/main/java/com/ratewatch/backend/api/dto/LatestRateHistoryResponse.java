package com.ratewatch.backend.api.dto;

import com.ratewatch.backend.cache.LatestRate;
import com.ratewatch.backend.entity.RateHistory;

import java.math.BigDecimal;
import java.time.Instant;

public record LatestRateHistoryResponse(
  BigDecimal usdToVnd,
  BigDecimal eurToVnd,
  Instant fetchedAt,
  Instant nextUpdateAt
) {
  public static LatestRateHistoryResponse from(RateHistory history) {
    return new LatestRateHistoryResponse(
      history.getUsdToVnd(),
      history.getEurToVnd(),
      history.getFetchedAt(),
      history.getNextUpdateAt()
    );
  }

  public static LatestRateHistoryResponse from(LatestRate history) {
    return new LatestRateHistoryResponse(
      history.usdToVnd(),
      history.eurToVnd(),
      history.fetchedAt(),
      history.nextUpdateAt()
    );
  }
}
