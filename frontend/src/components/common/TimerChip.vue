<script setup lang="ts">
import { computed } from 'vue'

import { formatRemaining } from '@/composables/useCountdown'
import { reservationStatusLabels } from '@/constants/statusLabels'
import AppIcon from './AppIcon.vue'

/**
 * 타이머는 부모가 useCountdown으로 돌리고 남은 시간만 넘긴다.
 * compact: 카드용. 앞의 "결제 대기 · "를 뺀다
 * expiredLabel: 0초 뒤 문구. 무료 승계(수락)처럼 결제가 아닌 화면에서 바꾼다
 */
const {
  remainingMs,
  compact = false,
  expiredLabel = '결제 기한 만료',
} = defineProps<{ remainingMs: number; compact?: boolean; expiredLabel?: string }>()

const URGENT_MS = 60_000

const isExpired = computed(() => remainingMs <= 0)

const toneClass = computed(() => {
  if (isExpired.value) return 'bg-(--fp-bg-muted) text-(--fp-text-secondary)'
  if (remainingMs < URGENT_MS) return 'bg-(--fp-status-expired-bg) text-(--fp-status-expired-fg)'
  return 'bg-(--fp-brand-subtle) text-(--fp-brand-on-subtle)'
})
</script>

<template>
  <!-- 매초 읽히지 않게 aria-live를 붙이지 않는다 -->
  <span
    role="timer"
    class="type-body-s-strong inline-flex h-[28px] shrink-0 items-center gap-(--fp-space-4) rounded-(--fp-radius-full) px-(--fp-space-12) py-(--fp-space-4) whitespace-nowrap"
    :class="toneClass"
  >
    <span class="flex size-[16px] shrink-0 items-center justify-center">
      <AppIcon name="clock" :size="12" />
    </span>
    <span v-if="isExpired">{{ expiredLabel }}</span>
    <!-- type-*의 font가 tabular-nums를 초기화하므로 숫자만 안쪽 요소로 감싼다 -->
    <span v-else>
      <template v-if="!compact">{{ reservationStatusLabels.HELD }} · </template>
      <span class="tabular-nums">{{ formatRemaining(remainingMs) }}</span> 남음
    </span>
  </span>
</template>
