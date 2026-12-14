package com.ratewatch.backend.usecase;

import com.ratewatch.backend.usecase.dto.LatestRateResult;
import com.ratewatch.backend.cache.LatestRate;
import com.ratewatch.backend.cache.LatestRateCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class GetLatestRateUseCase {
    private final LatestRateCache cache;

    public LatestRateResult execute() {
        Optional<LatestRate> latestRate = cache.getLatest();

        if (latestRate.isPresent()) {
            return LatestRateResult.fromCache(latestRate.get());
        } else {
            throw UseCaseException.rateHistoryNotFound();
        }
    }
}