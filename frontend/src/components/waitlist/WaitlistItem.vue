<script setup lang="ts">
import type { MyWaitlistItem } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import QueueBadge from '@/components/common/QueueBadge.vue'
import { formatSlotPeriod } from '@/utils/format'

/** 대기 1건. OFFERED의 결제 안내와 버튼은 #67에서 붙인다 */
const { item } = defineProps<{ item: MyWaitlistItem }>()
const emit = defineEmits<{ cancel: [] }>()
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
      :aria-label="`${item.slot.facilityName} ${formatSlotPeriod(item.slot.startAt, item.slot.endAt)} ${item.slot.spaceName} 대기 취소`"
      @click="emit('cancel')"
    >
      대기 취소
    </AppButton>
  </article>
</template>
