package com.ratewatch.backend.usecase.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record LatestRateResult(
    BigDecimal usdToVnd,
    BigDecimal eurToVnd,
    Instant fetchedAt,
    Instant nextUpdateAt
) {
    public static LatestRateResult fromCache(com.ratewatch.backend.cache.LatestRate cache) {
        return new LatestRateResult(
            cache.usdToVnd(),
            cache.eurToVnd(),
            cache.fetchedAt(),
            cache.nextUpdateAt()
        );
    }

    public static LatestRateResult fromEntity(com.ratewatch.backend.entity.RateHistory entity) {
        return new LatestRateResult(
            entity.getUsdToVnd(),
            entity.getEurToVnd(),
            entity.getFetchedAt(),
            entity.getNextUpdateAt()
        );
    }
}