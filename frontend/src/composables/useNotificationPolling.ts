import { computed, onUnmounted, provide, watch, type InjectionKey } from 'vue'
import { useRoute } from 'vue-router'

import {
  getMyNotifications,
  markAllNotificationsRead,
  markNotificationRead,
} from '@/api/notification'
import { useAuthStore } from '@/stores/useAuthStore'
import { useNotificationStore } from '@/stores/useNotificationStore'
import { POLLING_INTERVAL_MS, usePolling } from './usePolling'

export const markNotificationsReadKey: InjectionKey<(notificationId?: number) => Promise<void>> =
  Symbol('markNotificationsRead')

/** AppLayout에서 알림함과 헤더가 쓸 서버 스냅샷을 한 번만 조회한다. */
export function useNotificationPolling(): void {
  const auth = useAuthStore()
  const notifications = useNotificationStore()
  const route = useRoute()
  const userId = computed(() => (auth.status === 'signedIn' ? auth.user?.userId : undefined))
  let session = new AbortController()
  let needsFullRefresh = true

  const { data, error, refresh } = usePolling(
    async (interval) => {
      // 진입·탭 복귀·읽음의 전체 조회가 실패하면 다음 주기에 다시 시도한다.
      if (!interval) needsFullRefresh = true
      const after = needsFullRefresh ? undefined : notifications.cursor
      const result = await getMyNotifications(after, session.signal)
      return { result, incremental: after !== undefined }
    },
    POLLING_INTERVAL_MS,
    { enabled: () => userId.value !== undefined },
  )

  watch(
    data,
    (response) => {
      if (!response) return
      notifications.apply(response.result, response.incremental)
      if (!response.incremental) needsFullRefresh = false
    },
    { flush: 'sync' },
  )
  watch(
    error,
    (failure) => {
      notifications.error = failure
    },
    { flush: 'sync' },
  )

  function resetSession(): void {
    session.abort()
    session = new AbortController()
    needsFullRefresh = true
    notifications.reset()
  }

  watch(
    userId,
    (currentId, previousId) => {
      // 로그인 시작과 로그아웃은 enabled가 처리한다. 계정 교체 시에는 활성 상태가 그대로다.
      if (previousId === undefined) return
      resetSession()
      if (currentId !== undefined) void refresh()
    },
    { flush: 'sync' },
  )
  watch(
    () => route.name,
    (name) => {
      if (name === 'notifications') void refresh()
    },
  )

  onUnmounted(() => {
    session.abort()
    notifications.reset()
  })

  provide(markNotificationsReadKey, async (notificationId) => {
    const { signal } = session
    try {
      if (notificationId === undefined) await markAllNotificationsRead(signal)
      else await markNotificationRead(notificationId, signal)
    } catch (error) {
      if (!signal.aborted) throw error
      return
    }

    if (!signal.aborted) await refresh()
  })
}
