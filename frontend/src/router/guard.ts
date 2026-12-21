import type { Router } from 'vue-router'

import { useAuthStore } from '@/stores/useAuthStore'
import { toSafeRedirect } from './redirect'

export function setupAuthGuard(router: Router): void {
  router.beforeEach(async (to) => {
    const auth = useAuthStore()

    if (to.meta.access === 'public') {
      // 헤더 이름에만 필요하므로 기다리지 않는다
      void auth.ensureLoaded()
      return true
    }

    await auth.ensureLoaded()

    if (to.meta.access === 'guest') {
      return auth.status === 'signedIn' ? toSafeRedirect(router, to.query.redirect) : true
    }

    // unknown(확인 실패)은 통과시킨다. 실제 보호는 서버가 하고, 401이 오면 아래 핸들러가 로그인으로 보낸다
    if (auth.status === 'signedOut') {
      return { name: 'login', query: { redirect: to.fullPath } }
    }
    return true
  })
}

/** API가 401 UNAUTHORIZED를 줬을 때 로그인 화면으로 보낸다. main.ts에서 api/client.ts에 등록한다. */
export function createUnauthorizedHandler(router: Router): () => void {
  return () => {
    // 이동보다 먼저 바꿔야 guest 가드가 로그인 화면에서 되돌려 보내지 않는다
    useAuthStore().markSignedOut()

    const current = router.currentRoute.value
    if (current.meta.access === 'guest') return
    // push면 뒤로 갔을 때 다시 로그인으로 튕긴다
    void router.replace({ name: 'login', query: { redirect: current.fullPath } })
  }
}
