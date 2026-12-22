<script setup lang="ts">
import { computed } from 'vue'

import type { ReservationSlot } from '@/api/types'
import { formatPrice, formatSlotPeriod } from '@/utils/format'

/** 예약 정보 카드 (Figma RESV-g). 예약자·예약 번호는 넘길 때만 행을 그린다 */
const { reservationSlot, holderName, reservationNo } = defineProps<{
  /** slot은 Vue 예약어(slot 속성)와 겹쳐 이 이름을 쓴다 */
  reservationSlot: ReservationSlot
  holderName?: string
  reservationNo?: string
}>()

const rows = computed(() => {
  const list = [
    { label: '일시', value: formatSlotPeriod(reservationSlot.startAt, reservationSlot.endAt) },
    { label: '코트', value: reservationSlot.spaceName },
    { label: '이용료', value: formatPrice(reservationSlot.price) },
  ]
  if (holderName) list.push({ label: '예약자', value: holderName })
  if (reservationNo) list.push({ label: '예약 번호', value: reservationNo })
  return list
})
</script>

<template>
  <section
    class="rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) pt-(--fp-space-16) pb-(--fp-space-20)"
  >
    <h2 class="type-body-l-strong wrap-anywhere break-keep text-(--fp-text-primary)">
      {{ reservationSlot.facilityName }}
    </h2>
    <dl class="mt-(--fp-space-8) flex flex-col gap-(--fp-space-8)">
      <div
        v-for="row in rows"
        :key="row.label"
        class="flex items-baseline justify-between gap-(--fp-space-12)"
      >
        <dt class="type-caption shrink-0 text-(--fp-text-secondary)">{{ row.label }}</dt>
        <dd class="type-body-s min-w-0 text-right wrap-anywhere text-(--fp-text-primary)">
          {{ row.value }}
        </dd>
      </div>
    </dl>
  </section>
</template>
