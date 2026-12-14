package com.ratewatch.backend.usecase;

public class UseCaseException extends RuntimeException {
    private final String code;

    public UseCaseException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static UseCaseException invalidDateRange() {
        return new UseCaseException("INVALID_DATE_RANGE", "The start date must not be after the end date");
    }

    public static UseCaseException invalidPagination(String detail) {
        return new UseCaseException("INVALID_PAGINATION", detail);
    }

    public static UseCaseException invalidSortField(String field) {
        return new UseCaseException("INVALID_SORT_FIELD", "Unsupported sort field: " + field);
    }

    public static UseCaseException invalidSortDirection() {
        return new UseCaseException("INVALID_SORT_DIRECTION", "Invalid sort direction");
    }

    public static UseCaseException rateHistoryNotFound() {
        return new UseCaseException("RATE_HISTORY_NOT_FOUND", "No rate history found");
    }
}