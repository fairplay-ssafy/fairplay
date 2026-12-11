package com.fairplay.global.error;

import lombok.Getter;

/**
 * 비즈니스 오류. {@code throw new BusinessException(ErrorCode.SLOT_FULL)}처럼 던지면 GlobalExceptionHandler가
 * ApiResponse로 바꾼다. 화면에 필요한 값이 있으면 data에 담는다 (예: 마감 시 현재 대기 인원).
 */
@Getter
public class BusinessException extends RuntimeException {

  private final ErrorCode errorCode;
  private final transient Object data;

  public BusinessException(ErrorCode errorCode) {
    this(errorCode, null);
  }

  public BusinessException(ErrorCode errorCode, Object data) {
    super(errorCode.getMessage());
    this.errorCode = errorCode;
    this.data = data;
  }
}
