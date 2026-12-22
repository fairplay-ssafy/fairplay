import type {
  FacilitySlot,
  FacilitySummary,
  MyReservationListItem,
  ReservationStatus,
  ReservationType,
  WaitlistStatus,
} from '@/api/types'
import { formatPrice } from '@/utils/format'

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

/** 홈 결제 필요 카드 묶음 제목 (docs/api-spec.md 6번 GET /api/me/reservations/active) */
export const activeReservationTitles: Record<ReservationType, string> = {
  NORMAL: '진행 중인 예약',
  SUCCESSION: '대기했던 자리가 잡혔어요',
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

/** 시설 카드의 빈자리 요약 색. available: 빈자리 있음, waiting: 마감·대기 있음, none: 둘 다 0 */
export type FacilityAvailabilityTone = 'available' | 'waiting' | 'none'

/**
 * 시설 카드 상태 문구 (docs/api-spec.md 4번 카드 표시, adr/37).
 * 빈자리가 있으면 "오늘 빈자리 N", 없고 대기가 있으면 "마감 · 대기 N명", 둘 다 0이면 "오늘 빈자리 없음".
 * 오늘이 아닌 날짜를 골랐으면(otherDate) "오늘"을 뺀다.
 * 0/0은 슬롯이 없는 시설과 모두 마감·대기 없음이 구별되지 않아 어느 쪽에도 맞는 문구를 쓴다.
 */
export function facilityAvailability(
  item: Pick<FacilitySummary, 'availableSlotCount' | 'waitingCount'>,
  otherDate = false,
): { label: string; tone: FacilityAvailabilityTone } {
  const prefix = otherDate ? '' : '오늘 '
  if (item.availableSlotCount > 0) {
    return { label: `${prefix}빈자리 ${item.availableSlotCount}`, tone: 'available' }
  }
  if (item.waitingCount > 0) {
    return { label: `마감 · 대기 ${item.waitingCount}명`, tone: 'waiting' }
  }
  return { label: `${prefix}빈자리 없음`, tone: 'none' }
}

/**
 * 지도 핀 문구 (docs/api-spec.md 4번). 빈자리가 있으면 "빈자리 N", 없으면 "대기 N"(둘 다 0이면 "대기 0").
 * N은 고른 날짜의 값이다
 */
export function facilityPinLabel(
  item: Pick<FacilitySummary, 'availableSlotCount' | 'waitingCount'>,
): { label: string; tone: Exclude<FacilityAvailabilityTone, 'none'> } {
  if (item.availableSlotCount > 0) {
    return { label: `빈자리 ${item.availableSlotCount}`, tone: 'available' }
  }
  return { label: `대기 ${item.waitingCount}`, tone: 'waiting' }
}

/** 슬롯 카드 상태 문구 색. available: 예약 가능, full: 마감, mine: 내 예약·대기, past: 지난 슬롯 */
export type SlotTone = 'available' | 'full' | 'mine' | 'past'

/**
 * 슬롯 카드 상태 문구 (Figma SlotCard, docs/api-spec.md 4번 슬롯 목록).
 * 남은 자리 숫자는 내려오지 않아 쓰지 않는다. MY_RESERVATION은 예약 상태가 응답에 없어 "내 예약"만 쓴다.
 * MY_WAITLIST의 순번은 WAITING일 때만 오므로 없으면(OFFERED) "내 대기"만 쓴다.
 */
export function slotStateLabel(
  slot: Pick<FacilitySlot, 'state' | 'price' | 'waitingCount' | 'myRank' | 'myAhead'>,
): { label: string; tone: SlotTone } {
  switch (slot.state) {
    case 'AVAILABLE':
      return { label: `${formatPrice(slot.price)} · 예약 가능`, tone: 'available' }
    case 'FULL':
      return { label: `마감 · 대기 ${slot.waitingCount}명`, tone: 'full' }
    case 'PAST':
      return { label: '지난 슬롯', tone: 'past' }
    case 'MY_RESERVATION':
      return { label: '내 예약', tone: 'mine' }
    case 'MY_WAITLIST': {
      if (slot.myRank === null) return { label: '내 대기', tone: 'mine' }
      const ahead = slot.myAhead ? ` · 내 앞 ${slot.myAhead}명` : ''
      return { label: `내 대기 · ${slot.myRank}번${ahead}`, tone: 'mine' }
    }
  }
}
