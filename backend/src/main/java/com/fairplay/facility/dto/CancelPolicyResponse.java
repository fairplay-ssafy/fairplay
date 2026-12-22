package com.fairplay.facility.dto;

/**
 * 취소 정책 (docs/api-spec.md 4번 시설 상세 cancelPolicy). 원본 안내문이 아니라 앱 정책값 {@code
 * fairplay.cancel.deadline-minutes}에서 만든다.
 *
 * @param hoursBefore 이용 시작 몇 시간 전까지 취소할 수 있는지
 * @param refund 취소하면 돌려받는 금액. 이 앱은 취소 수수료가 없어 항상 {@link #FULL_REFUND}다
 */
public record CancelPolicyResponse(int hoursBefore, String refund) {

  public static final String FULL_REFUND = "FULL";
}
