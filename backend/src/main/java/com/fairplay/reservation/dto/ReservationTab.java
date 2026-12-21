package com.fairplay.reservation.dto;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import com.fairplay.global.error.InvalidInputData.FieldMessage;
import java.util.List;

/** 내 예약 목록의 탭. */
public enum ReservationTab {
  UPCOMING,
  PAST;

  /** 쿼리 파라미터 tab은 소문자 upcoming, past만 받는다. 없거나 다른 값이면 400 INVALID_INPUT이다. */
  public static ReservationTab from(String tab) {
    if ("upcoming".equals(tab)) {
      return UPCOMING;
    }
    if ("past".equals(tab)) {
      return PAST;
    }
    throw new BusinessException(
        ErrorCode.INVALID_INPUT,
        new InvalidInputData(
            List.of(new FieldMessage("tab", ErrorCode.INVALID_INPUT.getMessage()))));
  }
}
