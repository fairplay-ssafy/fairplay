import type { ReservationStatus, WaitlistStatus } from '@/api/types'

/** 상태값 → 화면 문구 변환은 이 파일에서만 한다. 화면에 HELD 같은 상태값을 그대로 쓰지 않는다. */
export const reservationStatusLabels: Record<ReservationStatus, string> = {
  HELD: '결제 대기',
  CONFIRMED: '확정',
  CANCELLED: '취소',
  EXPIRED: '만료',
}

export const waitlistStatusLabels: Record<WaitlistStatus, string> = {
  WAITING: '대기 중',
  OFFERED: '자리 배정됨',
  ASSIGNED: '확정',
  OFFER_EXPIRED: '기한 지남',
  SKIPPED_LIMIT: '한도로 건너뜀',
  CANCELLED: '대기 취소',
}
