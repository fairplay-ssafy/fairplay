<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'

import symbolUrl from '@/assets/fairplay-symbol.svg'
import { useAuthStore } from '@/stores/useAuthStore'
import { useNotificationStore } from '@/stores/useNotificationStore'
import AppIcon from './AppIcon.vue'

/** title이 없으면 제목 자리에 FairPlay 심볼을 보여 준다 (홈) */
const { title } = defineProps<{ title?: string }>()

const auth = useAuthStore()
const notifications = useNotificationStore()

const unreadCount = computed(() => notifications.unreadCount)
const bellLabel = computed(() =>
  unreadCount.value > 0 ? `알림, 안 읽은 알림 ${unreadCount.value}개` : '알림',
)
</script>

<template>
  <header
    class="flex h-[56px] shrink-0 items-center bg-(--fp-bg-default) pr-[14px] pl-(--fp-space-20)"
  >
    <h1 class="type-title-s shrink-0 text-(--fp-text-primary)">
      <template v-if="title">{{ title }}</template>
      <img v-else :src="symbolUrl" alt="FairPlay" width="24" height="24" />
    </h1>

    <!-- 누르는 영역은 헤더 높이 전체, 보이는 배지는 28px. 확인 전(idle·unknown)에는 비워 둔다 -->
    <div class="ml-auto flex h-full min-w-0 pl-(--fp-space-12)">
      <RouterLink
        v-if="auth.status === 'signedIn'"
        :to="{ name: 'account' }"
        class="flex min-w-0 items-center"
        :aria-label="`${auth.displayName} 님, 내 정보`"
      >
        <span class="name-badge type-body-s">
          <span class="truncate">{{ auth.displayName }}</span>
          <span class="shrink-0 whitespace-pre"> 님</span>
        </span>
      </RouterLink>
      <RouterLink
        v-else-if="auth.status === 'signedOut'"
        :to="{ name: 'login', query: { redirect: $route.fullPath } }"
        class="flex items-center"
      >
        <span class="name-badge type-body-s">로그인</span>
      </RouterLink>
    </div>

    <RouterLink
      :to="{ name: 'notifications' }"
      class="relative ml-[6px] flex size-[40px] shrink-0 items-center justify-center text-(--fp-text-primary)"
      :aria-label="bellLabel"
    >
      <AppIcon name="bell" :size="20" />
      <span
        v-if="unreadCount > 0"
        class="type-label absolute top-(--fp-space-2) right-0 flex h-[18px] min-w-[18px] items-center justify-center rounded-(--fp-radius-full) bg-(--fp-text-danger) px-(--fp-space-4) text-(--fp-text-inverse)"
      >
        {{ unreadCount }}
      </span>
    </RouterLink>
  </header>
</template>

<style scoped>
.name-badge {
  display: flex;
  align-items: center;
  min-width: 0;
  height: 28px;
  padding-inline: var(--fp-space-12);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-muted);
  color: var(--fp-text-primary);
}
</style>
