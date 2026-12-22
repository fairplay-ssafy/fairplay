import { http, unwrap } from './client'
import type { ApiResponse, MyReservationDetailResponse } from './types'

/** GET /api/me/reservations/{reservationId} — 예약 상세. 확정 상세·결제 화면·지난 알림이 함께 쓴다 */
export function getMyReservation(reservationId: number): Promise<MyReservationDetailResponse> {
  return unwrap(
    http.get<ApiResponse<MyReservationDetailResponse>>(`/me/reservations/${reservationId}`),
  )
}
