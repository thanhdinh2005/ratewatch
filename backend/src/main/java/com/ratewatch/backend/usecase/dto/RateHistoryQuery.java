package com.ratewatch.backend.usecase.dto;

import java.time.Instant;

public record RateHistoryQuery(
    Instant from,
    Instant to,
    int pageNo,
    int pageSize,
    String sortBy,
    String sortDir
) {
    public static RateHistoryQuery of(
        Instant from, Instant to, int pageNo, int pageSize, String sortBy, String sortDir
    ) {
        return new RateHistoryQuery(from, to, pageNo, pageSize, sortBy, sortDir);
    }
}