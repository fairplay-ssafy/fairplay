package com.fairplay.waitlist;

/**
 * 승계 배정에서 1순위가 미리 잠근 사용자가 아니다. 잠금 전에 읽은 대기열과 실제 대기열이 달라졌다(그 사이 새 대기 등록이 커밋됨).
 *
 * <p>slot을 쥔 채 그 사람의 users 행을 잠그면 users → slot 순서와 엇갈려 교착이 날 수 있어, 같은 트랜잭션에서 이어가지 않고 예외로
 * 전체를 롤백한다. Consumer가 다시 받으면 새 대기열로 처음부터 잠근다 (adr/69-consumer-failure-policy.md의 재시도).
 *
 * <p>사용자에게 나가는 오류가 아니라서 BusinessException이 아니다.
 */
class CandidateNotLockedException extends RuntimeException {

  CandidateNotLockedException(Long slotId, Long waitlistId, Long userId) {
    super(
        "first waiting user was not locked in advance slotId="
            + slotId
            + " waitlistId="
            + waitlistId
            + " userId="
            + userId);
  }
}
