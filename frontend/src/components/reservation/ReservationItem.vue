<script setup lang="ts">
import { RouterLink, type RouteLocationRaw } from 'vue-router'

import type { MyReservationListItem } from '@/api/types'
import StatusBadge from '@/components/common/StatusBadge.vue'
import { formatSlotPeriod } from '@/utils/format'

/**
 * 내 예약 목록 카드 (Figma ReservationItem). 카드 전체가 링크다.
 * detail: 일시 뒤에 붙는 문구 (코트, 이용료, 지난 탭 부가 문구). aside 슬롯은 배지 오른쪽(TimerChip)
 */
const { item, to, detail } = defineProps<{
  item: MyReservationListItem
  to: RouteLocationRaw
  detail: string | null
}>()
</script>

<template>
  <RouterLink
    :to="to"
    class="block rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) pt-(--fp-space-12) pb-(--fp-space-16)"
  >
    <div class="flex items-center justify-between gap-(--fp-space-8)">
      <StatusBadge :status="item.status" />
      <slot name="aside" />
    </div>
    <h3
      class="type-body-m-strong mt-(--fp-space-8) wrap-anywhere break-keep text-(--fp-text-primary)"
    >
      {{ item.slot.facilityName }}
    </h3>
    <p class="type-caption mt-(--fp-space-4) wrap-anywhere text-(--fp-text-secondary)">
      {{ formatSlotPeriod(item.slot.startAt, item.slot.endAt)
      }}<template v-if="detail"> · {{ detail }}</template>
    </p>
  </RouterLink>
</template>
