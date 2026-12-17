package com.ratewatch.backend.api.controller;

import com.ratewatch.backend.api.dto.*;
import com.ratewatch.backend.api.error.AppException;
import com.ratewatch.backend.api.error.ErrorCode;
import com.ratewatch.backend.config.AttributionProperties;
import com.ratewatch.backend.usecase.GetLatestRateUseCase;
import com.ratewatch.backend.usecase.GetRateHistoryUseCase;
import com.ratewatch.backend.usecase.UseCaseException;
import com.ratewatch.backend.usecase.dto.LatestRateResult;
import com.ratewatch.backend.usecase.dto.RateHistoryPageResult;
import com.ratewatch.backend.usecase.dto.RateHistoryQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Set;

@RestController
@RequestMapping("/rates")
@RequiredArgsConstructor
public class RateController {
  private final GetLatestRateUseCase getLatestRateUseCase;
  private final GetRateHistoryUseCase getRateHistoryUseCase;
  private final AttributionProperties attributionProperties;

  @GetMapping("/latest")
  public ResponseEntity<AppResponse<LatestRateHistoryResponse>> getLatestHistory() {
    try {
      LatestRateResult result = getLatestRateUseCase.execute();
      return ResponseEntity.ok(AppResponse.success(from(result)));
    } catch (UseCaseException e) {
      throw mapUseCaseException(e);
    }
  }

  @GetMapping("/history")
  public ResponseEntity<PageResponse<RateHistoryResponse>> getHistory(
    @ModelAttribute HistoryFilter filter
  ) {
    validateApiFilter(filter);

    RateHistoryQuery query = toQuery(filter);

    try {
      RateHistoryPageResult result = getRateHistoryUseCase.execute(query);
      return ResponseEntity.ok(toPageResponse(result));
    } catch (UseCaseException e) {
      throw mapUseCaseException(e);
    }
  }

  @GetMapping("/attribution")
  public ResponseEntity<AppResponse<AttributionResponse>> getAttribution() {
    return ResponseEntity.ok(
      AppResponse.success(
        new AttributionResponse(
          attributionProperties.text(),
          attributionProperties.url())));
  }

  // Private helpers method
  private RateHistoryQuery toQuery(HistoryFilter filter) {
    return RateHistoryQuery.of(
      filter.getFrom(),
      filter.getTo(),
      filter.getPageNo(),
      filter.getPageSize(),
      filter.getSortBy(),
      filter.getSortDir().name()
    );
  }

  private PageResponse<RateHistoryResponse> toPageResponse(RateHistoryPageResult result) {
    return PageResponse.<RateHistoryResponse>builder()
      .content(result.getContent().stream()
        .map(this::toHistoryResponse)
        .toList())
      .pageNo(result.getPageNo())
      .pageSize(result.getPageSize())
      .totalElements(result.getTotalElements())
      .totalPages(result.getTotalPages())
      .first(result.isFirst())
      .last(result.isLast())
      .empty(result.isEmpty())
      .build();
  }

  private RateHistoryResponse toHistoryResponse(com.ratewatch.backend.usecase.dto.RateHistoryItem item) {
    return new RateHistoryResponse(
      item.usdToVnd(),
      item.eurToVnd(),
      item.fetchedAt()
    );
  }

  private LatestRateHistoryResponse from(LatestRateResult result) {
    return new LatestRateHistoryResponse(
      result.usdToVnd(),
      result.eurToVnd(),
      result.fetchedAt(),
      result.nextUpdateAt()
    );
  }

  private void validateApiFilter(HistoryFilter filter) {
    if (filter.getSortDir() == null) {
      throw new AppException(ErrorCode.INVALID_SORT_DIRECTION);
    }
  }

  private AppException mapUseCaseException(UseCaseException e) {
    ErrorCode errorCode = switch (e.getCode()) {
      case "INVALID_DATE_RANGE" -> ErrorCode.INVALID_DATE_RANGE;
      case "INVALID_PAGINATION" -> ErrorCode.INVALID_PAGINATION;
      case "INVALID_SORT_FIELD" -> ErrorCode.INVALID_SORT_FIELD;
      case "INVALID_SORT_DIRECTION" -> ErrorCode.INVALID_SORT_DIRECTION;
      case "RATE_HISTORY_NOT_FOUND" -> ErrorCode.RATE_HISTORY_NOT_FOUND;
      default -> ErrorCode.INTERNAL_ERROR;
    };
    return new AppException(errorCode);
  }
}
