<script setup lang="ts">
import { computed } from 'vue'

import type { Notification, NotificationType } from '@/api/types'
import { formatMonthDayTime } from '@/utils/format'
import AppIcon, { type IconName } from './AppIcon.vue'

const {
  item,
  pending = false,
  busy = false,
} = defineProps<{
  item: Notification
  pending?: boolean
  busy?: boolean
}>()
/** 예약이 있는 알림은 읽었어도 눌러서 열 수 있다(open). 없는 알림은 읽음 처리만 한다(read) */
const emit = defineEmits<{
  read: [notificationId: number]
  open: [item: Notification]
}>()

const canOpen = computed(() => item.reservationId !== null)
const isInert = computed(() => !canOpen.value && item.read)

const variants: Record<NotificationType, { icon: IconName; tone: string }> = {
  OFFERED: {
    icon: 'calendar',
    tone: 'bg-(--fp-brand-subtle) text-(--fp-brand-on-subtle)',
  },
  OFFER_EXPIRED: {
    icon: 'clock',
    tone: 'bg-(--fp-status-expired-bg) text-(--fp-status-expired-fg)',
  },
  HANDED_OVER: {
    icon: 'handover',
    tone: 'bg-(--fp-status-cancelled-bg) text-(--fp-status-cancelled-fg)',
  },
  REFUNDED: {
    icon: 'refund',
    tone: 'bg-(--fp-status-confirmed-bg) text-(--fp-status-confirmed-fg)',
  },
}

function press(): void {
  if (canOpen.value) emit('open', item)
  else if (!item.read && !busy) emit('read', item.notificationId)
}
</script>

<template>
  <button
    type="button"
    class="flex w-full items-start gap-(--fp-space-12) rounded-(--fp-radius-lg) border p-(--fp-space-12) text-left"
    :class="[
      item.read
        ? 'border-(--fp-border-default) bg-(--fp-bg-default)'
        : 'border-(--fp-border-brand) bg-(--fp-brand-subtle)',
      { 'cursor-pointer': !isInert },
    ]"
    :aria-disabled="!canOpen && (item.read || busy) ? true : undefined"
    :aria-busy="pending || undefined"
    :tabindex="isInert ? -1 : undefined"
    @click="press"
  >
    <span
      class="flex size-[36px] shrink-0 items-center justify-center rounded-(--fp-radius-full)"
      :class="variants[item.type].tone"
    >
      <AppIcon :name="variants[item.type].icon" :size="18" />
    </span>
    <span class="flex min-w-0 flex-1 flex-col gap-(--fp-space-4) wrap-anywhere break-keep">
      <span class="type-body-m-strong text-(--fp-text-primary)">{{ item.title }}</span>
      <span class="type-body-s text-(--fp-text-secondary)">{{ item.body }}</span>
      <time class="type-caption text-(--fp-text-secondary)" :datetime="item.createdAt">
        {{ formatMonthDayTime(item.createdAt) }}
      </time>
    </span>
    <span
      v-if="!item.read"
      class="mt-(--fp-space-8) size-[8px] shrink-0 rounded-(--fp-radius-full) bg-(--fp-brand-primary)"
      aria-hidden="true"
    ></span>
    <span v-if="!item.read" class="sr-only">안 읽은 알림</span>
  </button>
</template>
