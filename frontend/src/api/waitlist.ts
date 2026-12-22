import { http, unwrap } from './client'
import type { ApiResponse, MyWaitlistListResponse, WaitlistResponse } from './types'

/** GET /api/me/waitlists — 내 활성 대기 목록과 순번. 정렬은 서버가 한다 */
export function getMyWaitlists(): Promise<MyWaitlistListResponse> {
  return unwrap(http.get<ApiResponse<MyWaitlistListResponse>>('/me/waitlists'))
}

/** POST /api/slots/{slotId}/waitlist — 마감된 슬롯에 대기 등록. 본문 없음 */
export function registerWaitlist(slotId: number): Promise<WaitlistResponse> {
  return unwrap(http.post<ApiResponse<WaitlistResponse>>(`/slots/${slotId}/waitlist`))
}

/** DELETE /api/waitlists/{waitlistId} — 대기 취소. 204라 꺼낼 data가 없다 */
export async function cancelWaitlist(waitlistId: number): Promise<void> {
  await http.delete(`/waitlists/${waitlistId}`)
}
