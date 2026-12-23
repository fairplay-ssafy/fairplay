<script setup lang="ts">
import { RouterLink, type RouteMeta } from 'vue-router'

import AppIcon, { type IconName } from './AppIcon.vue'

type TabName = NonNullable<RouteMeta['tab']>

defineProps<{ active: TabName }>()

// name은 라우트 이름과 같다
const tabs: { name: TabName; label: string; icon: IconName }[] = [
  { name: 'home', label: '홈', icon: 'house' },
  { name: 'ai', label: 'AI 추천', icon: 'sparkles' },
  { name: 'reservations', label: '내 예약', icon: 'calendar' },
  { name: 'waitlists', label: '대기', icon: 'clock' },
  { name: 'notifications', label: '알림', icon: 'bell' },
]
</script>

<template>
  <nav
    class="sticky bottom-0 flex h-[65px] shrink-0 border-t border-(--fp-border-default) bg-(--fp-bg-default)"
    aria-label="하단 메뉴"
  >
    <RouterLink
      v-for="tab in tabs"
      :key="tab.name"
      :to="{ name: tab.name }"
      class="flex flex-1 flex-col items-center justify-center gap-(--fp-space-4)"
      :class="
        tab.name === active
          ? 'type-caption-strong text-(--fp-text-brand)'
          : 'type-caption text-(--fp-text-secondary)'
      "
      :aria-current="tab.name === active ? 'page' : undefined"
    >
      <AppIcon :name="tab.icon" :size="21" />
      {{ tab.label }}
    </RouterLink>
  </nav>
</template>
