package com.fairplay.global.response;

import com.fairplay.global.error.ErrorCode;

/**
 * 모든 API 응답의 공통 모양: { code, message, data }.
 *
 * <p>성공은 컨트롤러에서 {@code return ApiResponse.ok(dto)}로 직접 만든다. 성공 여부는 HTTP 상태 코드로 판단하므로
 * success 필드는 두지 않는다. 실패는 {@code GlobalExceptionHandler}가 {@link #error(ErrorCode)}로 만든다.
 */
public record ApiResponse<T>(String code, String message, T data) {

  private static final String OK = "OK";

  public static <T> ApiResponse<T> ok(T data) {
    return new ApiResponse<>(OK, null, data);
  }

  public static ApiResponse<Void> ok() {
    return new ApiResponse<>(OK, null, null);
  }

  public static ApiResponse<Void> error(ErrorCode errorCode) {
    return new ApiResponse<>(errorCode.name(), errorCode.getMessage(), null);
  }

  public static <T> ApiResponse<T> error(ErrorCode errorCode, T data) {
    return new ApiResponse<>(errorCode.name(), errorCode.getMessage(), data);
  }

  /** 명세가 같은 오류 코드에 경우별 문구를 정한 경우 (BusinessException의 message) */
  public static <T> ApiResponse<T> error(ErrorCode errorCode, String message, T data) {
    return new ApiResponse<>(errorCode.name(), message, data);
  }
}
