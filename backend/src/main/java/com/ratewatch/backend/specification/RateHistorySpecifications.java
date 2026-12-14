package com.ratewatch.backend.specification;

import com.ratewatch.backend.usecase.dto.RateHistoryQuery;
import com.ratewatch.backend.entity.RateHistory;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;

public final class RateHistorySpecifications {

    private RateHistorySpecifications() {}

    public static Specification<RateHistory> byQuery(
        RateHistoryQuery query
    ) {
        return (root, querySpec, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (query.from() != null) {
                predicates.add(
                    cb.greaterThanOrEqualTo(
                        root.get("fetchedAt"),
                        query.from()
                    )
                );
            }

            if (query.to() != null) {
                predicates.add(
                    cb.lessThanOrEqualTo(
                        root.get("fetchedAt"),
                        query.to()
                    )
                );
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}