import { http, unwrap } from './client'
import type { ApiResponse, ServerTimeResponse } from './types'

/** GET /api/time — 앱 첫 진입, 백그라운드 탭 복귀 시 호출 */
export function getServerTime(): Promise<ServerTimeResponse> {
  return unwrap(http.get<ApiResponse<ServerTimeResponse>>('/time'))
}
