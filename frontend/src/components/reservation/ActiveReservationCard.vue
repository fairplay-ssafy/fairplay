<script setup lang="ts">
import { computed } from 'vue'

import type { ActiveReservationItem } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import { useCountdown } from '@/composables/useCountdown'
import { isFreeSuccession } from '@/constants/statusLabels'
import { formatPrice, formatSlotPeriod } from '@/utils/format'

/**
 * 홈 결제 필요 카드 (Figma ActiveReservationCard, HOME-a·HOME-c).
 * 목록이 HELD만 주므로 배지는 HELD로 고정한다. 카드마다 useCountdown을 하나 돌리고,
 * 0초가 되면 expire로 목록 재조회를 맡긴다 (만료 판단은 서버)
 */
const { item } = defineProps<{ item: ActiveReservationItem }>()
const emit = defineEmits<{ expire: [] }>()

const expiresAt = computed(() => item.expiresAt)
const { remainingMs } = useCountdown(expiresAt, { onExpire: () => emit('expire') })

// 무료 승계는 결제 대신 수락만 한다 (docs/api-spec.md 6번). 수락 화면 분기는 결제 화면(#52)이 한다
const actionLabel = computed(() => (isFreeSuccession(item) ? '예약 확정' : '결제 이어하기'))
</script>

<template>
  <!-- 승계 카드는 HOME-c처럼 주황 테두리·연한 배경으로 강조한다 -->
  <article
    class="rounded-(--fp-radius-lg) border p-(--fp-space-16)"
    :class="
      item.type === 'SUCCESSION'
        ? 'border-(--fp-status-pending-fg) bg-(--fp-status-pending-bg)'
        : 'border-(--fp-border-default) bg-(--fp-bg-default)'
    "
  >
    <div class="flex min-h-[28px] items-center justify-between gap-(--fp-space-8)">
      <StatusBadge status="HELD" />
      <TimerChip v-if="item.expiresAt" :remaining-ms="remainingMs" compact />
    </div>
    <h4
      class="type-body-m-strong mt-(--fp-space-12) wrap-anywhere break-keep text-(--fp-text-primary)"
    >
      {{ item.slot.facilityName }}
    </h4>
    <p class="type-caption mt-(--fp-space-2) wrap-anywhere text-(--fp-text-secondary)">
      {{ formatSlotPeriod(item.slot.startAt, item.slot.endAt) }} · {{ formatPrice(item.amount) }}
    </p>
    <AppButton
      size="medium"
      class="mt-(--fp-space-12) w-full"
      :to="{ name: 'payment', params: { reservationId: item.reservationId } }"
    >
      {{ actionLabel }}
    </AppButton>
  </article>
</template>
