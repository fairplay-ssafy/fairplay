import { http, unwrap } from './client'
import type { ApiResponse, MeResponse, MeUpdateRequest } from './types'

/** GET /api/me — 내 정보. 비로그인이면 401이지만 로그인 화면으로 보내지 않는다 (공개 화면에서도 부른다) */
export function getMe(): Promise<MeResponse> {
  return unwrap(http.get<ApiResponse<MeResponse>>('/me', { skipUnauthorizedHandler: true }))
}

/** PATCH /api/me — 알림 수신 동의 변경. 응답은 GET과 같은 형태다 */
export function updateMe(request: MeUpdateRequest): Promise<MeResponse> {
  return unwrap(http.patch<ApiResponse<MeResponse>>('/me', request))
}
