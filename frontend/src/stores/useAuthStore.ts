import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { getMe } from '@/api/me'
import { ApiError, type MeResponse } from '@/api/types'
import { toDisplayName } from '@/utils/format'

/** idle: 아직 묻지 않음, unknown: 물었지만 확인하지 못함 (5xx·네트워크 오류 등) */
export type AuthStatus = 'idle' | 'signedIn' | 'signedOut' | 'unknown'

/** 로그인·가입·시연 로그인·GET /api/me 응답에 모두 있는 값 */
export type AuthUser = Pick<MeResponse, 'userId' | 'name'>

export const useAuthStore = defineStore('auth', () => {
  const status = ref<AuthStatus>('idle')
  const user = ref<AuthUser | null>(null)
  const loadError = ref<Error | null>(null)
  let pending: Promise<void> | null = null

  /** 화면에 부르는 이름 (규칙은 utils/format.ts toDisplayName). "님"은 쓰는 쪽에서 붙인다 */
  const displayName = computed(() => toDisplayName(user.value?.name ?? ''))

  function isSettled(): boolean {
    return status.value === 'signedIn' || status.value === 'signedOut'
  }

  async function load(): Promise<void> {
    try {
      const me = await getMe()
      // 기다리는 동안 로그인·로그아웃했으면 그 결과가 더 최신이다
      if (!isSettled()) markSignedIn(me)
    } catch (error) {
      if (isSettled()) return
      if (error instanceof ApiError && error.code === 'UNAUTHORIZED') markSignedOut()
      else {
        loadError.value = error instanceof Error ? error : null
        status.value = 'unknown'
      }
    }
  }

  /** 로그인 여부를 아직 모르면 서버에 묻는다. 실패해도 reject하지 않고 unknown으로 남긴다. */
  function ensureLoaded(): Promise<void> {
    if (isSettled()) return Promise.resolve()
    pending ??= load().finally(() => {
      pending = null
    })
    return pending
  }

  function markSignedIn({ userId, name }: AuthUser): void {
    loadError.value = null
    user.value = { userId, name }
    status.value = 'signedIn'
  }

  function markSignedOut(): void {
    loadError.value = null
    user.value = null
    status.value = 'signedOut'
  }

  return { status, user, loadError, displayName, ensureLoaded, markSignedIn, markSignedOut }
})
