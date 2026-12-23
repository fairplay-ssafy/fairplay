<script setup lang="ts">
import { computed } from 'vue'

import type { MyReservationDetailResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import { formatDayTime, formatSlotPeriod, toSeoulDate } from '@/utils/format'

/** 넘어간 자리 안내 (Figma NOTI b). 승계 예약이 기한 만료된 경우에만 그린다 */
const { reservation } = defineProps<{ reservation: MyReservationDetailResponse }>()

/** 무료 승계는 결제가 아니라 수락 기한이다 */
const deadlineName = computed(() => (reservation.slot.price > 0 ? '결제 기한' : '수락 기한'))

// 지난 날짜면 시설 상세가 오늘로 바꿔 보여 준다
const facilityLink = computed(() => ({
  name: 'facility-detail',
  params: { facilityId: reservation.slot.facilityId },
  query: { date: toSeoulDate(Date.parse(reservation.slot.startAt)) },
}))
</script>

<template>
  <main class="flex flex-1 flex-col">
    <div class="flex flex-col gap-(--fp-space-24) px-(--fp-space-20) pt-(--fp-space-32)">
      <EmptyState
        icon="clock"
        title="다음 대기자에게 넘어간 자리예요"
        :description="`${deadlineName}이 지나 다음 대기자에게 배정됐어요.`"
      >
        <p v-if="reservation.expiresAt" class="type-caption text-(--fp-text-secondary)">
          {{ deadlineName }} {{ formatDayTime(reservation.expiresAt) }}
        </p>
      </EmptyState>

      <section
        class="rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-20)"
        aria-label="예약 정보"
      >
        <dl class="flex flex-col gap-(--fp-space-8)">
          <div class="flex items-baseline justify-between gap-(--fp-space-12)">
            <dt class="type-body-s shrink-0 text-(--fp-text-secondary)">시설</dt>
            <dd
              class="type-body-s-strong min-w-0 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
            >
              {{ reservation.slot.facilityName }}
            </dd>
          </div>
          <div class="flex items-baseline justify-between gap-(--fp-space-12)">
            <dt class="type-body-s shrink-0 text-(--fp-text-secondary)">일시</dt>
            <dd class="type-body-s-strong min-w-0 text-right text-(--fp-text-primary)">
              {{ formatSlotPeriod(reservation.slot.startAt, reservation.slot.endAt) }}
            </dd>
          </div>
          <div class="flex items-baseline justify-between gap-(--fp-space-12)">
            <dt class="type-body-s shrink-0 text-(--fp-text-brand)">내 순번</dt>
            <dd class="type-body-s-strong min-w-0 text-right text-(--fp-text-primary)">
              1순위 → 기한 만료
            </dd>
          </div>
        </dl>
      </section>
    </div>

    <div
      class="mt-auto flex flex-col gap-(--fp-space-8) px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)"
    >
      <AppButton class="w-full" :to="facilityLink">같은 시설 다른 시간 보기</AppButton>
      <AppButton class="w-full" variant="secondary" :to="{ name: 'notifications' }">
        알림 목록으로
      </AppButton>
    </div>
  </main>
</template>
