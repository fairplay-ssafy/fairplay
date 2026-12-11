package com.fairplay.global.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * docs/api-spec.md 10. 오류 코드와 1:1. 코드·HTTP 상태·문구를 바꾸거나 추가하려면 명세를 먼저 고친다.
 *
 * <p>message는 화면에 그대로 띄우는 사용자 문구다.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {
  UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요해요"),
  LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 맞지 않아요. 다시 확인해 주세요"),
  FORBIDDEN(HttpStatus.FORBIDDEN, "내 예약만 볼 수 있어요"),
  NOT_FOUND(HttpStatus.NOT_FOUND, "찾을 수 없어요"),
  INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력한 내용을 다시 확인해 주세요"),
  EMAIL_DUPLICATE(HttpStatus.CONFLICT, "이미 가입된 이메일이에요. 로그인해 주세요"),
  SLOT_FULL(HttpStatus.CONFLICT, "자리가 마감됐어요. 대기 등록할 수 있어요"),
  DAILY_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "같은 날 예약은 1건만 할 수 있어요"),
  SLOT_AVAILABLE(HttpStatus.CONFLICT, "아직 자리가 있어요. 바로 예약할 수 있어요"),
  WAITLIST_DUPLICATE(HttpStatus.CONFLICT, "이미 대기 중인 시간이에요"),
  WAITLIST_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "대기는 최대 3건까지 할 수 있어요"),
  PAYMENT_IN_PROGRESS(HttpStatus.CONFLICT, "결제 결과를 기다리고 있어요"),
  PAYMENT_EXPIRED(HttpStatus.CONFLICT, "결제 기한이 지났어요. 자리와 오늘 예약 한도가 돌아왔어요"),
  INVALID_STATE(HttpStatus.CONFLICT, "이미 다음 대기자에게 넘어간 자리예요"),
  CANCEL_DEADLINE_PASSED(HttpStatus.CONFLICT, "이용 1시간 전부터는 취소할 수 없어요"),
  INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "잠시 후 다시 시도해 주세요");

  private final HttpStatus status;
  private final String message;
}
