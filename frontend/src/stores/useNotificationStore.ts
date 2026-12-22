import { computed, shallowRef } from 'vue'
import { defineStore } from 'pinia'

import type { NotificationListResponse } from '@/api/types'

export const useNotificationStore = defineStore('notifications', () => {
  const snapshot = shallowRef<NotificationListResponse | null>(null)
  const error = shallowRef<Error | null>(null)
  const unreadCount = computed(() => snapshot.value?.unreadCount ?? 0)
  const cursor = computed(
    () =>
      snapshot.value?.items.reduce((latest, item) => Math.max(latest, item.notificationId), 0) ||
      undefined,
  )

  function apply(result: NotificationListResponse, incremental: boolean): void {
    if (!incremental || !snapshot.value) {
      snapshot.value = result
      return
    }

    const byId = new Map(snapshot.value.items.map((item) => [item.notificationId, item]))
    for (const item of result.items) byId.set(item.notificationId, item)
    // createdAt은 모두 +09:00 ISO 문자열이다. 원문을 비교해 마이크로초 정렬을 유지한다.
    const items = [...byId.values()].sort((a, b) => {
      if (a.createdAt === b.createdAt) return b.notificationId - a.notificationId
      return a.createdAt < b.createdAt ? 1 : -1
    })
    snapshot.value = { unreadCount: result.unreadCount, items }
  }

  function reset(): void {
    snapshot.value = null
    error.value = null
  }

  return { snapshot, error, unreadCount, cursor, apply, reset }
})
