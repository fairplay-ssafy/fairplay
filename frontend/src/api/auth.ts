import { http, unwrap } from './client'
import type { ApiResponse, SignupRequest, SignupResponse } from './types'

/**
 * POST /api/auth/signup — 회원가입 + 바로 로그인.
 * CSRF 토큰 쿠키가 있어야 하므로 부르기 직전에 getServerTime()으로 받아 둔다 (docs/api-spec.md 1번)
 */
export function signup(request: SignupRequest): Promise<SignupResponse> {
  return unwrap(http.post<ApiResponse<SignupResponse>>('/auth/signup', request))
}
