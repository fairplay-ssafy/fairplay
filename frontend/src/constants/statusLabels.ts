import type { MyReservationListItem, ReservationStatus, WaitlistStatus } from '@/api/types'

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

/** 무료 승계 예약. 결제 대신 수락만 하므로 "예약 확정"·"수락 기한"으로 안내한다 (docs/api-spec.md 6번) */
export function isFreeSuccession(item: Pick<MyReservationListItem, 'type' | 'slot'>): boolean {
  return item.type === 'SUCCESSION' && item.slot.price === 0
}

/** 지난 탭 카드의 부가 문구. 지난 탭에 오지 않는 HELD는 null */
export function pastReservationNote(item: MyReservationListItem): string | null {
  const refundSuffix = item.refunded ? ' · 환불 완료' : ''
  switch (item.status) {
    case 'CONFIRMED':
      return '이용 완료'
    case 'CANCELLED':
      return item.refunded ? '환불 완료' : '취소 완료'
    case 'EXPIRED':
      if (item.closeReason === 'ABANDONED') return `예약 포기${refundSuffix}`
      if (item.refunded) return `결제 기한 지남${refundSuffix}`
      return isFreeSuccession(item) ? '수락 기한 지남' : '결제 기한 지남'
    case 'HELD':
      return null
  }
}
