import { http, unwrap } from './client'
import type { ApiResponse, DemoLoginResponse, DemoUsersResponse } from './types'

/**
 * 시연 계정 API (docs/api-spec.md 3번). demo profile에서만 있고, 아니면 404 NOT_FOUND다.
 * GET /api/demo/users — 시연 계정 목록
 */
export function getDemoUsers(): Promise<DemoUsersResponse> {
  return unwrap(http.get<ApiResponse<DemoUsersResponse>>('/demo/users'))
}

/**
 * POST /api/demo/login/{userId} — 비밀번호 없이 그 사용자로 로그인.
 * CSRF 토큰 쿠키가 있어야 하므로 부르기 직전에 getServerTime()으로 받아 둔다 (docs/api-spec.md 1번)
 */
export function demoLogin(userId: number): Promise<DemoLoginResponse> {
  return unwrap(http.post<ApiResponse<DemoLoginResponse>>(`/demo/login/${userId}`))
}
