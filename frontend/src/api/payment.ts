import { http, unwrap } from './client'
import type { ApiResponse, CreatePaymentRequest, PaymentResponse } from './types'

/**
 * POST /api/reservations/{reservationId}/payments — 테스트 결제. 200(APPROVE·FAIL)과 202(DELAY)를 같게 다룬다.
 * 같은 idempotencyKey로 다시 보내면 서버가 처음 결과를 돌려준다.
 * 409 PAYMENT_EXPIRED면 ApiError.data가 PaymentExpiredData, PAYMENT_IN_PROGRESS면 PaymentInProgressData다
 */
export function createPayment(
  reservationId: number,
  request: CreatePaymentRequest,
): Promise<PaymentResponse> {
  return unwrap(
    http.post<ApiResponse<PaymentResponse>>(`/reservations/${reservationId}/payments`, request),
  )
}
