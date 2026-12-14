package com.ratewatch.backend.api.dto;


import com.fasterxml.jackson.annotation.JsonInclude;
import com.ratewatch.backend.api.error.ErrorCode;
import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.time.Instant;

@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AppResponse<T> {

  private final boolean success;
  private final int status;
  private final String code;
  private final String message;
  private final String traceId;
  private final T data;
  private final Instant timestamp;

  private AppResponse(boolean success, int status, String code, String message, String traceId, T data) {
    this.success = success;
    this.status = status;
    this.code = code;
    this.message = message;
    this.traceId = traceId;
    this.data = data;
    this.timestamp = Instant.now();
  }

  public static <T> AppResponse<T> success(T data) {
    return new AppResponse<>(true, 200, null, null, null, data);
  }

  public static <T> AppResponse<T> success(T data, String traceId) {
    return new AppResponse<>(true, 200, null, null, traceId, data);
  }
  public static <T> AppResponse<T> created(T data) {
    return new AppResponse<>(
      true,
      201,
      null,
      null,
      null,
      data
    );
  }

  public static <T> AppResponse<T> success(T data, HttpStatus status) {
    return new AppResponse<>(true, status.value(), null, null, null, data);
  }

  public static <T> AppResponse<T> error(ErrorCode errorCode, String traceId) {
    return new AppResponse<>(false, errorCode.getStatus().value(),
      errorCode.getCode(), errorCode.getDefaultMessage(), traceId, null);
  }

  public static <T> AppResponse<T> error(ErrorCode errorCode, String customMessage, String traceId) {
    return new AppResponse<>(false, errorCode.getStatus().value(),
      errorCode.getCode(), customMessage, traceId, null);
  }
}
