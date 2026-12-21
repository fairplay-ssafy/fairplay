import type { Router } from 'vue-router'

const BASE_ORIGIN = 'http://app.invalid'

function isSameOrigin(path: string): boolean {
  try {
    return new URL(path, BASE_ORIGIN).origin === BASE_ORIGIN
  } catch {
    return false
  }
}

/**
 * 로그인 뒤 돌아갈 경로를 검사한다. 주소창에서 누구나 바꿀 수 있는 값이라 앱 안의 화면만 허용하고,
 * 외부 주소·없는 경로·로그인/회원가입 화면이면 홈('/')을 돌려준다.
 */
export function toSafeRedirect(router: Router, value: unknown): string {
  if (typeof value !== 'string' || !value.startsWith('/') || !isSameOrigin(value)) return '/'

  const target = router.resolve(value)
  if (target.name === 'not-found' || target.meta.access === 'guest') return '/'
  return value
}
