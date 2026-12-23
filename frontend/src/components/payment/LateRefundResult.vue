<script setup lang="ts">
import { computed, nextTick, onMounted, useTemplateRef } from 'vue'

import type { MyReservationDetailResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ReservationInfoCard from '@/components/reservation/ReservationInfoCard.vue'
import { formatPrice, toSeoulDate } from '@/utils/format'

/**
 * 늦은 결제 자동 환불 안내 (Figma Design PAY-f). 결제 기한이 지난 뒤 승인이 와서 서버가 환불한 예약
 * (EXPIRED + latestPayment REFUNDED)에 그린다. 일반·승계 예약 모두 같은 화면이다 (#54 계획 6번)
 */
const { reservation } = defineProps<{ reservation: MyReservationDetailResponse }>()

/** 환불한 금액. 실제 결제 금액(latestPayment.amount)을 쓰고, 없으면 이용료를 쓴다 */
const refundAmount = computed(() => reservation.latestPayment?.amount ?? reservation.slot.price)

// 지난 날짜면 시설 상세가 오늘로 바꿔 보여 준다
const facilityLink = computed(() => ({
  name: 'facility-detail',
  params: { facilityId: reservation.slot.facilityId },
  query: { date: toSeoulDate(Date.parse(reservation.slot.startAt)) },
}))

const banner = useTemplateRef('banner')

// PAY-c에서 바뀌어 들어오면 [내 예약에서 확인하기]가 사라져 포커스가 body로 빠진다. 그때만 안내로 옮긴다
onMounted(async () => {
  await nextTick()
  const active = document.activeElement
  if (active === null || active === document.body) banner.value?.focus({ preventScroll: true })
})
</script>

<template>
  <main class="flex flex-1 flex-col">
    <div class="flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-20)">
      <p
        ref="banner"
        tabindex="-1"
        class="type-body-s-strong rounded-(--fp-radius-lg) bg-(--fp-feedback-danger-subtle) px-(--fp-space-16) py-(--fp-space-20) break-keep text-(--fp-text-danger) outline-none"
      >
        기한이 지난 결제를 자동으로 환불했어요
      </p>

      <section
        class="flex flex-col gap-(--fp-space-16) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) py-(--fp-space-20)"
        aria-label="환불 내역"
      >
        <div class="flex items-center gap-(--fp-space-12)">
          <StatusBadge :status="reservation.status" />
          <p class="type-body-l-strong min-w-0 break-keep text-(--fp-text-primary)">
            {{ formatPrice(refundAmount) }}을 환불했어요
          </p>
        </div>
        <p class="type-caption break-keep text-(--fp-text-secondary)">
          환불 내역은 내 예약의 지난 탭에서 볼 수 있어요.
        </p>
      </section>

      <ReservationInfoCard :reservation-slot="reservation.slot" aria-label="예약 정보" />
    </div>

    <div class="mt-auto px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)">
      <AppButton class="w-full" :to="facilityLink">다른 시간 보기</AppButton>
    </div>
  </main>
</template>
