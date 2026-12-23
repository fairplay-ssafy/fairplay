import { http, unwrap } from './client'
import type {
  ApiResponse,
  LoginRequest,
  LoginResponse,
  SignupRequest,
  SignupResponse,
} from './types'

/**
 * POST /api/auth/signup — 회원가입 + 바로 로그인.
 * CSRF 토큰 쿠키가 있어야 하므로 부르기 직전에 getServerTime()으로 받아 둔다 (docs/api-spec.md 1번)
 */
export function signup(request: SignupRequest): Promise<SignupResponse> {
  return unwrap(http.post<ApiResponse<SignupResponse>>('/auth/signup', request))
}

/**
 * POST /api/auth/login — 로그인. 실패는 401 LOGIN_FAILED 하나뿐이다.
 * CSRF 토큰 쿠키가 있어야 하므로 부르기 직전에 getServerTime()으로 받아 둔다 (docs/api-spec.md 1번)
 */
export function login(request: LoginRequest): Promise<LoginResponse> {
  return unwrap(http.post<ApiResponse<LoginResponse>>('/auth/login', request))
}

/**
 * POST /api/auth/logout — 로그아웃. 204라 본문이 없다. 세션만 끊고 예약·대기는 그대로다.
 * 이미 세션이 끊겨 401이어도 로그아웃된 것과 같으므로 로그인 화면으로 보내지 않는다 (화면이 성공처럼 처리한다)
 */
export async function logout(): Promise<void> {
  await http.post('/auth/logout', null, { skipUnauthorizedHandler: true })
}
