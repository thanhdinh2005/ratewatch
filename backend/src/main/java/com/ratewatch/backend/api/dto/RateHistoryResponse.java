package com.ratewatch.backend.api.dto;

import com.ratewatch.backend.entity.RateHistory;

import java.math.BigDecimal;
import java.time.Instant;

public record RateHistoryResponse(
  BigDecimal usdToVnd,
  BigDecimal eurToVnd,
  Instant fetchedAt
) {
  public static RateHistoryResponse from(RateHistory history) {
    return new RateHistoryResponse(
      history.getUsdToVnd(),
      history.getEurToVnd(),
      history.getFetchedAt()
    );
  }
}
