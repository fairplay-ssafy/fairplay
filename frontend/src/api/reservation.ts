import { http, unwrap } from './client'
import type { ApiResponse, CancelReservationResponse, MyReservationDetailResponse } from './types'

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
