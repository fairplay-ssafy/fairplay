import { http, unwrap } from './client'
import type {
  AbandonReservationResponse,
  ActiveReservationListResponse,
  ApiResponse,
  CancelReservationResponse,
  MyReservationDetailResponse,
  MyReservationListResponse,
  ReservationResponse,
  ReservationTab,
} from './types'

/**
 * POST /api/reservations — 선착순 예약. 201(새로 잡음)과 200(진행 중인 내 예약 반환)을 같게 다룬다.
 * 409 SLOT_FULL이면 ApiError.data가 SlotFullData다
 */
export function createReservation(slotId: number): Promise<ReservationResponse> {
  return unwrap(http.post<ApiResponse<ReservationResponse>>('/reservations', { slotId }))
}

/** GET /api/me/reservations?tab=upcoming|past — 내 예약 목록. 예정·지난 판정과 정렬은 서버가 한다 */
export function getMyReservations(tab: ReservationTab): Promise<MyReservationListResponse> {
  return unwrap(
    http.get<ApiResponse<MyReservationListResponse>>('/me/reservations', { params: { tab } }),
  )
}

/**
 * GET /api/me/reservations/active — 홈 결제 필요 카드(HELD만). 홈은 공개 화면이라
 * 401이어도 로그인 화면으로 보내지 않는다 (api/me.ts getMe와 같다)
 */
export function getMyActiveReservations(): Promise<ActiveReservationListResponse> {
  return unwrap(
    http.get<ApiResponse<ActiveReservationListResponse>>('/me/reservations/active', {
      skipUnauthorizedHandler: true,
    }),
  )
}

/** GET /api/me/reservations/{reservationId} — 예약 상세. 확정 상세·결제 화면·지난 알림이 함께 쓴다 */
export function getMyReservation(reservationId: number): Promise<MyReservationDetailResponse> {
  return unwrap(
    http.get<ApiResponse<MyReservationDetailResponse>>(`/me/reservations/${reservationId}`),
  )
}

/** POST /api/reservations/{reservationId}/cancel — 확정 예약 취소 + 모의 환불. 본문 없음 */
export function cancelReservation(reservationId: number): Promise<CancelReservationResponse> {
  return unwrap(
    http.post<ApiResponse<CancelReservationResponse>>(`/reservations/${reservationId}/cancel`),
  )
}

/**
 * POST /api/reservations/{reservationId}/abandon — 임시 예약 포기 · 배정 포기. HELD일 때만. 본문 없음.
 * 결과를 기다리는 결제가 있으면 409 PAYMENT_IN_PROGRESS, 이미 확정·만료면 409 INVALID_STATE
 */
export function abandonReservation(reservationId: number): Promise<AbandonReservationResponse> {
  return unwrap(
    http.post<ApiResponse<AbandonReservationResponse>>(`/reservations/${reservationId}/abandon`),
  )
}

/**
 * POST /api/reservations/{reservationId}/confirm — 무료 승계 예약 수락. 본문 없음.
 * 이미 수락해 CONFIRMED면 200으로 같은 예약을 돌려준다. 유료·일반 예약, 기한 지남, 만료·포기는 409 INVALID_STATE
 */
export function confirmReservation(reservationId: number): Promise<ReservationResponse> {
  return unwrap(
    http.post<ApiResponse<ReservationResponse>>(`/reservations/${reservationId}/confirm`),
  )
}
