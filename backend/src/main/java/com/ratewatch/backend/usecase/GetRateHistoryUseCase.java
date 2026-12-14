package com.ratewatch.backend.usecase;

import com.ratewatch.backend.usecase.dto.RateHistoryItem;
import com.ratewatch.backend.usecase.dto.RateHistoryPageResult;
import com.ratewatch.backend.usecase.dto.RateHistoryQuery;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.repository.RateHistoryRepository;
import com.ratewatch.backend.specification.RateHistorySpecifications;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.Set;

import static org.springframework.data.domain.Sort.Direction;

@Service
@RequiredArgsConstructor
@Slf4j
public class GetRateHistoryUseCase {
    private final RateHistoryRepository rateHistoryRepository;

    public RateHistoryPageResult execute(RateHistoryQuery query) {
        validateQuery(query);

        Pageable pageable = PageRequest.of(
            query.pageNo(),
            query.pageSize(),
            Sort.by(Direction.fromString(query.sortDir()), query.sortBy()).and(Sort.by("id"))
        );

        Page<RateHistory> history = rateHistoryRepository.findAll(
            RateHistorySpecifications.byQuery(query),
            pageable
        );

        Page<RateHistoryItem> items = history.map(RateHistoryItem::fromEntity);

        return RateHistoryPageResult.from(items);
    }

    private void validateQuery(RateHistoryQuery query) {
        if (query.from() != null
            && query.to() != null
            && query.from().isAfter(query.to())) {
            throw UseCaseException.invalidDateRange();
        }

        if (query.pageNo() < 0 || query.pageSize() < 1
            || query.pageSize() > 100) {
            throw UseCaseException.invalidPagination(
                "pageNo must be >= 0, pageSize must be between 1 and 100"
            );
        }

        Set<String> allowedSortFields = Set.of(
            "fetchedAt",
            "createdAt"
        );

        if (!allowedSortFields.contains(query.sortBy())) {
            throw UseCaseException.invalidSortField(query.sortBy());
        }

        if (query.sortDir() == null) {
            throw UseCaseException.invalidSortDirection();
        }
    }
}