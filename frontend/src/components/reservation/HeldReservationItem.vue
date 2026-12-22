<script setup lang="ts">
import { computed } from 'vue'

import type { MyReservationListItem } from '@/api/types'
import TimerChip from '@/components/common/TimerChip.vue'
import { useCountdown } from '@/composables/useCountdown'
import { formatPrice } from '@/utils/format'
import ReservationItem from './ReservationItem.vue'

/**
 * 결제(무료 승계는 수락)를 기다리는 예약 카드. HOME-a "진행 중인 예약" 카드에서 버튼을 뺀 모양이고 카드 전체가 결제 화면 링크다.
 * 카드마다 useCountdown을 하나 돌리고, 0초가 되면 expire로 목록 재조회를 맡긴다 (만료 판단은 서버)
 */
const { item } = defineProps<{ item: MyReservationListItem }>()
const emit = defineEmits<{ expire: [] }>()

// HELD일 때만 기한을 넘긴다. 확정 뒤에도 expiresAt이 남아 있어 그대로 넘기면 onExpire가 불린다
const expiresAt = computed(() => (item.status === 'HELD' ? item.expiresAt : null))
const { remainingMs } = useCountdown(expiresAt, { onExpire: () => emit('expire') })
</script>

<template>
  <ReservationItem
    :item="item"
    :to="{ name: 'payment', params: { reservationId: item.reservationId } }"
    :detail="formatPrice(item.slot.price)"
  >
    <template v-if="item.expiresAt" #aside>
      <TimerChip :remaining-ms="remainingMs" compact />
    </template>
  </ReservationItem>
</template>
