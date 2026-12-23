<script setup lang="ts">
import { nextTick, onMounted, useTemplateRef } from 'vue'

import type { MyReservationDetailResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import ReservationInfoCard from '@/components/reservation/ReservationInfoCard.vue'

/**
 * 결제 응답 지연 안내 (Figma Design PAY-c). 결과를 기다리는 결제가 있는 동안 그린다.
 * 결제·포기 버튼은 두지 않는다. 결과 조회(2초 polling)와 남은 시간(useCountdown)은 화면이 맡고,
 * 예약 하나에 타이머 하나라 remainingMs·remainingLabel을 받아 칩과 큰 숫자에 함께 쓴다
 */
const { reservation, remainingMs, remainingLabel } = defineProps<{
  reservation: MyReservationDetailResponse
  remainingMs: number
  remainingLabel: string
}>()

const banner = useTemplateRef('banner')

// 결제창에서 지연을 고르면 누른 결제 버튼이 사라져 포커스가 body로 빠진다. 그때만 안내로 옮겨 읽어 주게 한다
// (PaymentExpiredResult와 같은 처리. role="alert"를 함께 달면 두 번 읽힌다)
onMounted(async () => {
  await nextTick()
  const active = document.activeElement
  if (active === null || active === document.body) banner.value?.focus({ preventScroll: true })
})
</script>

<template>
  <main class="flex flex-1 flex-col">
    <div class="flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-20)">
      <section
        class="flex flex-col items-center rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-20) text-center break-keep"
        aria-label="남은 시간"
      >
        <TimerChip :remaining-ms="remainingMs" />
        <!-- 칩이 같은 시간을 읽어 주므로 큰 숫자는 스크린리더에서 뺀다.
             type-*의 font가 tabular-nums를 초기화하므로 숫자는 안쪽 요소로 감싼다 -->
        <p class="type-display-timer mt-(--fp-space-8) text-(--fp-text-primary)" aria-hidden="true">
          <span class="tabular-nums">{{ remainingLabel }}</span>
        </p>
        <!-- 기한이 지나면 결과가 와도 확정되지 않고 환불되므로(api-spec 5번) 이 안내는 기한 안에만 보여 준다 -->
        <p v-if="remainingMs > 0" class="type-caption mt-(--fp-space-8) text-(--fp-text-secondary)">
          기한 안에 결과가 오면 확정돼요
        </p>
      </section>

      <div class="flex flex-col gap-(--fp-space-12)">
        <p
          ref="banner"
          tabindex="-1"
          class="type-body-s-strong rounded-(--fp-radius-lg) bg-(--fp-brand-subtle) px-(--fp-space-16) py-(--fp-space-20) break-keep text-(--fp-text-brand) outline-none"
        >
          결제 결과를 기다리고 있어요
        </p>
        <p class="type-caption break-keep text-(--fp-text-secondary)">
          응답이 늦어지고 있어요. 내 예약에서도 확인할 수 있어요.
        </p>
      </div>

      <ReservationInfoCard
        class="mt-(--fp-space-8)"
        :reservation-slot="reservation.slot"
        aria-label="예약 정보"
      />
    </div>

    <div class="mt-auto px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)">
      <AppButton class="w-full" :to="{ name: 'reservations' }">내 예약에서 확인하기</AppButton>
    </div>
  </main>
</template>
