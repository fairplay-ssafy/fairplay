<script setup lang="ts">
import { computed } from 'vue'

import type { MyWaitlistItem } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import QueueBadge from '@/components/common/QueueBadge.vue'
import { isFreeSuccession } from '@/constants/statusLabels'
import { formatSlotPeriod } from '@/utils/format'

/**
 * 대기 1건. OFFERED는 [결제하러 가기](무료는 [예약 확정])와 [배정 포기]를 보여 준다.
 * 무료 [예약 확정]은 결제 화면을 거치지 않고 confirm을 알린다. 요청은 부모가 한다 (#178)
 */
const { item, confirming = false } = defineProps<{
  item: MyWaitlistItem
  /** 무료 승계 수락 요청 중. 그동안 [배정 포기]도 막는다 */
  confirming?: boolean
}>()
const emit = defineEmits<{ cancel: []; abandon: []; confirm: [] }>()

const name = computed(
  () =>
    `${item.slot.facilityName} ${formatSlotPeriod(item.slot.startAt, item.slot.endAt)} ${item.slot.spaceName}`,
)
// OFFERED는 항상 승계 예약이다
const isFree = computed(() => isFreeSuccession({ type: 'SUCCESSION', slot: item.slot }))
const actionLabel = computed(() => (isFree.value ? '예약 확정' : '결제하러 가기'))
</script>

<template>
  <article
    class="rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) pt-(--fp-space-12) pb-(--fp-space-16)"
  >
    <QueueBadge
      v-if="item.status === 'WAITING'"
      status="WAITING"
      :rank="item.rank"
      :ahead="item.ahead"
    />
    <QueueBadge v-else status="OFFERED" />
    <h2
      class="type-body-m-strong mt-(--fp-space-8) wrap-anywhere break-keep text-(--fp-text-primary)"
    >
      {{ item.slot.facilityName }}
    </h2>
    <p class="type-caption mt-(--fp-space-4) wrap-anywhere text-(--fp-text-secondary)">
      {{ formatSlotPeriod(item.slot.startAt, item.slot.endAt) }} · {{ item.slot.spaceName }}
    </p>
    <AppButton
      v-if="item.status === 'WAITING'"
      class="mt-(--fp-space-12) w-full"
      variant="secondary"
      size="medium"
      :aria-label="`${name} 대기 취소`"
      @click="emit('cancel')"
    >
      대기 취소
    </AppButton>
    <div v-else class="mt-(--fp-space-12) flex flex-wrap gap-(--fp-space-8)">
      <AppButton
        v-if="isFree"
        class="min-w-max flex-1"
        variant="secondary"
        size="medium"
        :loading="confirming"
        :aria-label="`${name} ${actionLabel}`"
        @click="emit('confirm')"
      >
        {{ actionLabel }}
      </AppButton>
      <AppButton
        v-else
        class="min-w-max flex-1"
        variant="secondary"
        size="medium"
        :to="{ name: 'payment', params: { reservationId: item.reservationId } }"
        :aria-label="`${name} ${actionLabel}`"
      >
        {{ actionLabel }}
      </AppButton>
      <AppButton
        class="min-w-max flex-1"
        variant="ghost"
        size="medium"
        :disabled="confirming"
        :aria-label="`${name} 배정 포기`"
        @click="emit('abandon')"
      >
        배정 포기
      </AppButton>
    </div>
  </article>
</template>
