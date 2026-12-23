<script setup lang="ts">
import { computed } from 'vue'

import type { FacilitySlot } from '@/api/types'
import { slotStateLabel, type SlotTone } from '@/constants/statusLabels'
import { formatTimeRange } from '@/utils/format'
import AppButton from './AppButton.vue'

/**
 * 슬롯 목록 카드 (Figma SlotCard). 상태는 서버가 준 state 그대로 그린다.
 * [예약]·[대기 등록]은 이벤트만 알리고, [내 예약 보기]·[내 순번 보기]는 링크다.
 * 지난 슬롯은 할 일이 없어 버튼을 두지 않는다 (Design의 비활성 [마감]과 다름).
 * 무료 슬롯(price 0)은 결제 없이 바로 확정되므로 [예약] 대신 [예약 확정]이라 쓴다 (Design에는 [예약]만 있음).
 * item: 슬롯 목록 응답의 항목 그대로. loading: 이 카드의 요청이 진행 중이면 버튼을 막는다
 */
const { item, loading = false } = defineProps<{ item: FacilitySlot; loading?: boolean }>()

const emit = defineEmits<{
  reserve: [slot: FacilitySlot]
  waitlist: [slot: FacilitySlot]
}>()

const status = computed(() => slotStateLabel(item))

// 지난 슬롯 글자는 흐리게 보이도록 Design은 tertiary지만, 읽어야 하는 글자라 secondary를 쓰고 배경으로 구분한다
const toneClass: Record<SlotTone, string> = {
  available: 'text-(--fp-text-secondary)',
  full: 'text-(--fp-text-danger)',
  mine: 'text-(--fp-text-brand)',
  past: 'text-(--fp-text-secondary)',
}

const cardClass = computed(() => {
  if (item.state === 'MY_RESERVATION' || item.state === 'MY_WAITLIST') {
    return 'border-(--fp-border-brand) bg-(--fp-bg-default)'
  }
  if (item.state === 'PAST') return 'border-(--fp-border-default) bg-(--fp-bg-subtle)'
  return 'border-(--fp-border-default) bg-(--fp-bg-default)'
})
</script>

<template>
  <article
    class="flex items-center gap-(--fp-space-12) rounded-(--fp-radius-lg) border p-(--fp-space-16)"
    :class="cardClass"
  >
    <div class="min-w-0 flex-1">
      <h3
        class="type-body-l-strong"
        :class="item.state === 'PAST' ? 'text-(--fp-text-secondary)' : 'text-(--fp-text-primary)'"
      >
        {{ formatTimeRange(item.startAt, item.endAt) }}
      </h3>
      <p class="type-body-s mt-(--fp-space-4) break-keep" :class="toneClass[status.tone]">
        {{ status.label }}
      </p>
    </div>

    <div v-if="item.state !== 'PAST'" class="slot-action shrink-0">
      <AppButton
        v-if="item.state === 'AVAILABLE'"
        size="medium"
        :loading="loading"
        @click="emit('reserve', item)"
      >
        {{ item.price === 0 ? '예약 확정' : '예약' }}
      </AppButton>
      <AppButton
        v-else-if="item.state === 'FULL'"
        variant="secondary"
        size="medium"
        :loading="loading"
        @click="emit('waitlist', item)"
      >
        대기 등록
      </AppButton>
      <AppButton
        v-else-if="item.state === 'MY_RESERVATION' && item.myReservationId !== null"
        variant="ghost"
        size="medium"
        :to="{ name: 'reservation-detail', params: { reservationId: item.myReservationId } }"
      >
        내 예약 보기
      </AppButton>
      <AppButton
        v-else-if="item.state === 'MY_WAITLIST'"
        variant="ghost"
        size="medium"
        :to="{ name: 'waitlists' }"
      >
        내 순번 보기
      </AppButton>
    </div>
  </article>
</template>

<style scoped>
/* 보이는 버튼은 40px(Medium)이고, 누르는 영역은 위아래로 2px씩 넓혀 44px로 맞춘다 */
.slot-action :deep(.app-button)::before {
  content: '';
  position: absolute;
  inset: -2px 0;
}

.slot-action :deep(.app-button):focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
