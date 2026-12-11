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
    class="inline-flex items-center px-2 py-0.5 text-xs font-semibold"
    :style="{
      background: `var(--fp-status-${tone}-bg)`,
      color: `var(--fp-status-${tone}-fg)`,
      borderRadius: 'var(--fp-radius-sm)',
    }"
  >
    {{ reservationStatusLabels[status] }}
  </span>
</template>
