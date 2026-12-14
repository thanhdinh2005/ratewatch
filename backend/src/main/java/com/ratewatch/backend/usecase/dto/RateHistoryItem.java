package com.ratewatch.backend.usecase.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record RateHistoryItem(
    BigDecimal usdToVnd,
    BigDecimal eurToVnd,
    Instant fetchedAt
) {
    public static RateHistoryItem fromEntity(com.ratewatch.backend.entity.RateHistory entity) {
        return new RateHistoryItem(
            entity.getUsdToVnd(),
            entity.getEurToVnd(),
            entity.getFetchedAt()
        );
    }
}