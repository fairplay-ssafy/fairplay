import { http, unwrap } from './client'
import type { ApiResponse, MyWaitlistListResponse } from './types'

/** GET /api/me/waitlists — 내 활성 대기 목록과 순번. 정렬은 서버가 한다 */
export function getMyWaitlists(): Promise<MyWaitlistListResponse> {
  return unwrap(http.get<ApiResponse<MyWaitlistListResponse>>('/me/waitlists'))
}

/** DELETE /api/waitlists/{waitlistId} — 대기 취소. 204라 꺼낼 data가 없다 */
export async function cancelWaitlist(waitlistId: number): Promise<void> {
  await http.delete(`/waitlists/${waitlistId}`)
}
