<script setup lang="ts">
import { computed, nextTick, onMounted, useTemplateRef } from 'vue'

import type { MyReservationDetailResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import { formatPrice, formatSlotPeriod, toSeoulDate } from '@/utils/format'

/**
 * 결제 기한 만료 안내. 일반 예약은 Figma Design PAY-e, 유료 승계 예약은 PAY-h를 그린다.
 * message: 결제 중 받은 409 PAYMENT_EXPIRED의 서버 message. 없으면(조회로 만료를 안 경우) Design 문구를 쓴다.
 * 승계(PAY-h)는 [이 시간에 다시 대기 등록]을 누르면 register를 보낸다. API 호출과 결과 토스트는 화면이 맡고,
 * 요청 중에는 registering을 넘긴다
 */
const {
  reservation,
  message = null,
  registering = false,
} = defineProps<{
  reservation: MyReservationDetailResponse
  message?: string | null
  registering?: boolean
}>()

const emit = defineEmits<{ register: [] }>()

const isSuccession = computed(() => reservation.type === 'SUCCESSION')

const bannerText = computed(() => {
  // "서버 message 그대로" 규칙의 예외: 서버의 PAYMENT_EXPIRED message가 승계 예약에서도 일반 문구
  // ("자리와 오늘 예약 한도가 돌아왔어요")로 와서(백엔드 버그, #55 계획) 승계는 docs/api-spec.md 10번
  // PAYMENT_EXPIRED의 승계 문구를 그대로 고정해 보여 준다. 조회로 만료를 안 경우에도 같은 문구다
  if (isSuccession.value) return '결제 기한이 지났어요. 자리는 다음 대기자에게 넘어갔어요'
  return message ?? '결제 기한이 지났어요. 자리와 오늘 예약 한도가 돌아왔어요'
})

// 승계: Design(PAY-h)은 "대기 2순위에게 배정됐어요"지만 다음 배정 순번은 응답에 없어 순번 없이 쓴다 (#55 계획 2번).
// 서버가 주는 오류 문구가 아니라 화면 안내 문구다
const caption = computed(() =>
  isSuccession.value ? '다음 대기자에게 배정됐어요' : '다른 시간은 바로 예약할 수 있어요',
)

// 지난 날짜면 시설 상세가 오늘로 바꿔 보여 준다
const facilityLink = computed(() => ({
  name: 'facility-detail',
  params: { facilityId: reservation.slot.facilityId },
  query: { date: toSeoulDate(Date.parse(reservation.slot.startAt)) },
}))

const banner = useTemplateRef('banner')

// 결제 화면에서 바뀌어 들어오면 누른 버튼(결제·포기)이 사라져 포커스가 body로 빠진다. 그때만 안내로 옮겨
// 읽어 주게 한다 (role="alert"를 함께 달면 두 번 읽힌다)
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
        class="type-body-s rounded-(--fp-radius-md) bg-(--fp-feedback-danger-subtle) px-(--fp-space-16) py-(--fp-space-12) break-keep text-(--fp-text-danger) outline-none"
      >
        {{ bannerText }}
      </p>

      <section
        class="flex flex-col items-center rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-20) text-center break-keep"
        aria-label="남은 시간"
      >
        <TimerChip :remaining-ms="0" />
        <!-- 칩이 "결제 기한 만료"를 읽어 주므로 큰 숫자는 스크린리더에서 뺀다 -->
        <p class="type-display-timer mt-(--fp-space-8) text-(--fp-text-primary)" aria-hidden="true">
          <span class="tabular-nums">0:00</span>
        </p>
        <p class="type-caption mt-(--fp-space-8) text-(--fp-text-secondary)">
          {{ caption }}
        </p>
      </section>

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
            <dt class="type-body-s shrink-0 text-(--fp-text-secondary)">이용료</dt>
            <dd class="type-body-s-strong min-w-0 text-right text-(--fp-text-primary)">
              {{ formatPrice(reservation.slot.price) }}
            </dd>
          </div>
        </dl>
      </section>
    </div>

    <div
      v-if="isSuccession"
      class="mt-auto flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)"
    >
      <AppButton class="w-full" :to="facilityLink">같은 시설 다른 시간 보기</AppButton>
      <AppButton
        class="w-full"
        variant="secondary"
        :loading="registering"
        @click="emit('register')"
      >
        이 시간에 다시 대기 등록
      </AppButton>
    </div>
    <div v-else class="mt-auto px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)">
      <AppButton class="w-full" :to="facilityLink">다른 시간 보기</AppButton>
    </div>
  </main>
</template>
