<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { getServerTimeOffsetMs } from '@/api/client'
import { ApiError, type Notification } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import AppHeader from '@/components/common/AppHeader.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import NotificationItem from '@/components/common/NotificationItem.vue'
import { markNotificationsReadKey } from '@/composables/useNotificationPolling'
import { useAuthStore } from '@/stores/useAuthStore'
import { useNotificationStore } from '@/stores/useNotificationStore'
import { useToastStore } from '@/stores/useToastStore'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const notifications = useNotificationStore()
const toast = useToastStore()
const markNotificationsRead = inject(markNotificationsReadKey)!
const pendingRead = ref<number | 'all' | null>(null)
const isRetryingAuth = ref(false)

const seoulDate = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Seoul',
  year: 'numeric',
  month: 'numeric',
  day: 'numeric',
})

function seoulDay(time: number): number {
  const parts = seoulDate.formatToParts(time)
  const part = (type: Intl.DateTimeFormatPartTypes) =>
    Number(parts.find((entry) => entry.type === type)?.value)
  return Date.UTC(part('year'), part('month') - 1, part('day'))
}

const sections = computed(() => {
  const today = seoulDay(Date.now() + getServerTimeOffsetMs())
  // 월요일 00:00 (서울 시간)부터 이번 주로 묶는다.
  const daysSinceMonday = (new Date(today).getUTCDay() + 6) % 7
  const weekStart = today - daysSinceMonday * 86_400_000
  const todayItems: Notification[] = []
  const weekItems: Notification[] = []
  const earlierItems: Notification[] = []

  for (const item of notifications.snapshot?.items ?? []) {
    const day = seoulDay(Date.parse(item.createdAt))
    if (day === today) todayItems.push(item)
    else if (day >= weekStart) weekItems.push(item)
    else earlierItems.push(item)
  }

  return [
    { title: '오늘', items: todayItems },
    { title: '이번 주', items: weekItems },
    { title: '이전', items: earlierItems },
  ]
})

async function markRead(notificationId?: number): Promise<void> {
  if (pendingRead.value !== null) return
  pendingRead.value = notificationId ?? 'all'
  try {
    await sendRead(notificationId)
  } finally {
    pendingRead.value = null
  }
}

async function sendRead(notificationId?: number): Promise<void> {
  try {
    await markNotificationsRead(notificationId)
  } catch (error) {
    if (error instanceof ApiError && error.code !== 'UNAUTHORIZED') toast.error(error.message)
  }
}

/**
 * 예약 화면으로 간다. 만료·확정 등 지금 보여 줄 화면은 결제 화면이 예약 상태를 조회해 정한다.
 * 읽음 처리는 기다리지 않고, 다른 읽음 요청 중이어도 이 알림의 읽음을 보낸다
 */
function open(item: Notification): void {
  if (item.reservationId === null) return
  if (!item.read) void sendRead(item.notificationId)
  void router.push({ name: 'payment', params: { reservationId: item.reservationId } })
}

async function retryAuth(): Promise<void> {
  isRetryingAuth.value = true
  try {
    await auth.ensureLoaded()
    if (auth.status === 'signedOut' && route.name === 'notifications')
      await router.replace({ name: 'login', query: { redirect: route.fullPath } })
  } finally {
    isRetryingAuth.value = false
  }
}
</script>

<template>
  <AppHeader title="알림" />
  <main
    class="flex flex-1 flex-col gap-(--fp-space-24) px-(--fp-space-20) py-(--fp-space-16)"
    :aria-busy="auth.status === 'signedIn' && !notifications.snapshot && !notifications.error"
  >
    <div v-if="auth.status === 'unknown'" class="flex flex-col items-start gap-(--fp-space-8)">
      <p v-if="auth.loadError" role="alert" class="type-body-s text-(--fp-text-danger)">
        {{ auth.loadError.message }}
      </p>
      <AppButton variant="ghost" size="medium" :loading="isRetryingAuth" @click="retryAuth">
        다시 시도
      </AppButton>
    </div>

    <p
      v-else-if="!notifications.snapshot && notifications.error"
      role="alert"
      class="type-body-s text-(--fp-text-danger)"
    >
      {{ notifications.error.message }}
    </p>

    <p
      v-else-if="!notifications.snapshot"
      role="status"
      class="type-body-s text-(--fp-text-secondary)"
    >
      알림을 불러오는 중이에요
    </p>

    <EmptyState
      v-else-if="notifications.snapshot.items.length === 0"
      class="flex-1 justify-center"
      icon="bell"
      title="아직 알림이 없어요"
      description="대기한 자리가 잡히거나 결제·환불 결과가 나오면 여기서 알려 드려요"
    />

    <template v-else>
      <template v-for="{ title, items } in sections" :key="title">
        <section
          v-if="title === '오늘' || items.length > 0"
          class="flex flex-col gap-(--fp-space-8)"
        >
          <div class="flex items-center justify-between gap-(--fp-space-8)">
            <h2 class="type-body-m-strong text-(--fp-text-primary)">
              {{ title
              }}<template v-if="title === '오늘'">
                · 안 읽은 알림 {{ notifications.unreadCount }}
              </template>
            </h2>
            <AppButton
              v-if="title === '오늘'"
              variant="ghost"
              size="medium"
              :disabled="notifications.unreadCount === 0 || typeof pendingRead === 'number'"
              :loading="pendingRead === 'all'"
              @click="markRead()"
            >
              모두 읽음
            </AppButton>
          </div>
          <ul v-if="items.length > 0" class="flex flex-col gap-(--fp-space-8)">
            <li v-for="item in items" :key="item.notificationId">
              <NotificationItem
                :item="item"
                :busy="pendingRead !== null"
                :pending="pendingRead === item.notificationId"
                @read="markRead"
                @open="open"
              />
            </li>
          </ul>
        </section>
      </template>
    </template>
  </main>
</template>
