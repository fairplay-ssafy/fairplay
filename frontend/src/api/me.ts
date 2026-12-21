import { http, unwrap } from './client'
import type { ApiResponse, MeResponse } from './types'

/** GET /api/me — 내 정보. 비로그인이면 401이지만 로그인 화면으로 보내지 않는다 (공개 화면에서도 부른다) */
export function getMe(): Promise<MeResponse> {
  return unwrap(http.get<ApiResponse<MeResponse>>('/me', { skipUnauthorizedHandler: true }))
}
