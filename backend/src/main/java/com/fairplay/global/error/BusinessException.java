package com.fairplay.global.error;

import lombok.Getter;

/**
 * 비즈니스 오류. {@code throw new BusinessException(ErrorCode.SLOT_FULL)}처럼 던지면 GlobalExceptionHandler가
 * ApiResponse로 바꾼다. 화면에 필요한 값이 있으면 data에 담는다 (예: 마감 시 현재 대기 인원).
 *
 * <p>같은 오류 코드라도 명세가 경우별 문구를 정한 곳(예: 승계 예약의 PAYMENT_EXPIRED)만 message를 넘긴다. 새 오류 코드를
 * 만드는 대신 docs/api-spec.md 10번 표의 문구를 그대로 쓴다.
 */
@Getter
public class BusinessException extends RuntimeException {

  private final ErrorCode errorCode;
  private final transient Object data;

  public BusinessException(ErrorCode errorCode) {
    this(errorCode, null);
  }

  public BusinessException(ErrorCode errorCode, Object data) {
    this(errorCode, errorCode.getMessage(), data);
  }

  public BusinessException(ErrorCode errorCode, String message, Object data) {
    super(message);
    this.errorCode = errorCode;
    this.data = data;
  }
}
