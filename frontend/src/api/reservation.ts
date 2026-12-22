import { http, unwrap } from './client'
import type {
  ApiResponse,
  CancelReservationResponse,
  MyReservationDetailResponse,
  MyReservationListResponse,
  ReservationTab,
} from './types'

/** GET /api/me/reservations?tab=upcoming|past — 내 예약 목록. 예정·지난 판정과 정렬은 서버가 한다 */
export function getMyReservations(tab: ReservationTab): Promise<MyReservationListResponse> {
  return unwrap(
    http.get<ApiResponse<MyReservationListResponse>>('/me/reservations', { params: { tab } }),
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
