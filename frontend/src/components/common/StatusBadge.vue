<script setup lang="ts">
import { computed } from 'vue'

import type { ReservationStatus } from '@/api/types'
import { reservationStatusLabels } from '@/constants/statusLabels'

const props = defineProps<{ status: ReservationStatus }>()

const tone = computed(
  () =>
    ({
      HELD: 'pending',
      CONFIRMED: 'confirmed',
      CANCELLED: 'cancelled',
      EXPIRED: 'expired',
    })[props.status],
)
</script>

<template>
  <span
    class="type-label inline-flex h-[24px] shrink-0 items-center gap-(--fp-space-4) rounded-(--fp-radius-sm) px-(--fp-space-8) py-(--fp-space-4) whitespace-nowrap"
    :style="{
      background: `var(--fp-status-${tone}-bg)`,
      color: `var(--fp-status-${tone}-fg)`,
    }"
  >
    <span class="size-[6px] rounded-(--fp-radius-full) bg-current" aria-hidden="true"></span>
    {{ reservationStatusLabels[status] }}
  </span>
</template>
