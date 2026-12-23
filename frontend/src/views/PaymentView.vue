<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { createPayment } from '@/api/payment'
import { getMyReservation } from '@/api/reservation'
import { ApiError, type ErrorCode, type PaymentScenario } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import TestPaymentSheet from '@/components/payment/TestPaymentSheet.vue'
import MissedOfferResult from '@/components/reservation/MissedOfferResult.vue'
import { useCountdown } from '@/composables/useCountdown'
import { POLLING_INTERVAL_MS, usePolling } from '@/composables/usePolling'
import { useToastStore } from '@/stores/useToastStore'
import { formatPrice, formatSlotPeriod } from '@/utils/format'

/**
 * 결제 화면 (Figma Design PAY-a). 유료 HELD 예약을 남은 시간과 함께 보여 주고 테스트 결제창(PAY-b)을 연다.
 * 기한이 지나 만료된 승계 예약은 넘어간 자리 화면(NOTI b)을 보여 주고, 그 밖의 HELD가 아닌 예약은 상세로 보낸다.
 * 무료 HELD(승계 수락)는 결제 UI 없이 예약 정보만 보여 준다 (수락은 다른 이슈)
 */

const route = useRoute()
const router = useRouter()
const toast = useToastStore()

const reservationId = computed(() => Number(route.params.reservationId))

// 0초 뒤에도 HELD로 올 수 있어 화면에 있는 동안 10초마다 다시 조회한다 (frontend/AGENTS.md)
const { data, error, refresh } = usePolling(
  () => getMyReservation(reservationId.value),
  POLLING_INTERVAL_MS,
)

/** 지금 주소의 예약. 예약 번호만 바뀐 직후에는 이전 예약의 응답이 남아 있어 걸러 낸다 */
const reservation = computed(() =>
  data.value?.reservationId === reservationId.value ? data.value : null,
)

const isHeld = computed(() => reservation.value?.status === 'HELD')
/** 승계받은 자리를 기한 안에 잡지 못해 만료된 예약 */
const missedOffer = computed(() => {
  const detail = reservation.value
  const isMissed =
    detail?.type === 'SUCCESSION' && detail.status === 'EXPIRED' && detail.closeReason === 'TIMEOUT'
  return isMissed ? detail : null
})
/** 결제할 금액. 무료(0원)면 결제 UI를 그리지 않는다 */
const amount = computed(() => reservation.value?.slot.price ?? 0)
const isPayable = computed(() => isHeld.value && amount.value > 0)

// HELD일 때만 기한을 넘긴다. 0초가 되면 서버 상태를 다시 조회하고, 만료 판단은 응답을 따른다
const expiresAt = computed(() => (isHeld.value ? (reservation.value?.expiresAt ?? null) : null))
const { remainingMs, label: remainingLabel } = useCountdown(expiresAt, {
  onExpire: () => void refresh(),
})

const isSheetOpen = ref(false)
const isPaying = ref(false)
/** 시트를 열어 둔 채 보여 줄 오류 (다시 시도할 수 있는 오류의 서버 message) */
const sheetError = ref<string | null>(null)
/** 결제창을 열 때 만든다. 열려 있는 동안 다시 보내면 같은 키를 써서 결제 시도가 하나만 생긴다 */
let idempotencyKey = ''
// 가장 최근 결제 요청의 번호. 다른 예약으로 옮기면 올려서 늦게 온 응답을 버린다
let latestPayment = 0

/** 다시 보내도 결과가 같은 오류(409, 403·404). 시트를 닫고 토스트 뒤 최신 상태를 다시 조회한다 */
const CLOSING_CODES: ErrorCode[] = [
  'PAYMENT_EXPIRED',
  'PAYMENT_IN_PROGRESS',
  'INVALID_STATE',
  'FORBIDDEN',
  'NOT_FOUND',
]

// 같은 화면에서 예약 번호만 바뀌어도(/pay/1 → /pay/2) 결제 상태를 비우고 다시 조회한다
watch(reservationId, () => {
  latestPayment++
  isPaying.value = false
  isSheetOpen.value = false
  sheetError.value = null
  void refresh()
})

// 결제할 수 없는 상태(확정·취소·만료)면 결제 화면 대신 예약 상세를 보여 준다. 넘어간 자리는 이 화면에서 알린다
watch(reservation, (detail) => {
  if (detail && detail.status !== 'HELD' && !missedOffer.value) {
    void router.replace({
      name: 'reservation-detail',
      params: { reservationId: detail.reservationId },
    })
  }
})

function openSheet(): void {
  idempotencyKey = crypto.randomUUID()
  sheetError.value = null
  isSheetOpen.value = true
}

async function pay(scenario: PaymentScenario): Promise<void> {
  const detail = reservation.value
  if (!detail || isPaying.value) return
  const id = detail.reservationId
  const request = ++latestPayment
  isPaying.value = true
  sheetError.value = null
  try {
    const result = await createPayment(id, { scenario, idempotencyKey })
    if (request !== latestPayment) return
    isSheetOpen.value = false
    if (result.status === 'APPROVED') {
      void router.replace({ name: 'reservation-detail', params: { reservationId: id } })
      return
    }
    // FAILED·PENDING: 자리는 그대로다. 실패 안내(#53)와 응답 대기 화면(#54)은 다른 이슈에서 그린다
    void refresh()
  } catch (reason) {
    if (request !== latestPayment) return
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    const message = reason instanceof Error ? reason.message : String(reason)
    if (reason instanceof ApiError && CLOSING_CODES.includes(reason.code)) {
      // 토스트가 시트 버튼을 가리므로 닫고 띄운다
      isSheetOpen.value = false
      toast.error(message)
      void refresh()
      return
    }
    // INVALID_INPUT·500·네트워크: 다시 시도할 수 있어 시트를 열어 둔 채 알린다 (같은 키로 다시 보낸다)
    sheetError.value = message
  } finally {
    if (request === latestPayment) isPaying.value = false
  }
}
</script>

<template>
  <NavHeader
    :title="missedOffer ? '알림' : '결제'"
    :fallback="missedOffer ? '/notifications' : '/reservations'"
  />

  <main
    v-if="!reservation && error"
    class="flex flex-1 items-center justify-center p-(--fp-space-20)"
  >
    <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
      {{ error.message }}
    </p>
  </main>

  <MissedOfferResult v-else-if="missedOffer" :reservation="missedOffer" />

  <main v-else-if="reservation && isHeld" class="flex flex-1 flex-col">
    <div class="flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-20)">
      <section
        v-if="isPayable"
        class="flex flex-col items-center rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-20) text-center break-keep"
        aria-label="남은 시간"
      >
        <TimerChip :remaining-ms="remainingMs" />
        <!-- 칩이 같은 시간을 읽어 주므로 큰 숫자는 스크린리더에서 뺀다.
             type-*의 font가 tabular-nums를 초기화하므로 숫자는 안쪽 요소로 감싼다 -->
        <p class="type-display-timer mt-(--fp-space-8) text-(--fp-text-primary)" aria-hidden="true">
          <span class="tabular-nums">{{ remainingLabel }}</span>
        </p>
        <p class="type-caption mt-(--fp-space-8) text-(--fp-text-secondary)">
          이 시간 안에 결제하면 확정돼요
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

    <div v-if="isPayable" class="mt-auto px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)">
      <AppButton class="w-full" :loading="isPaying" @click="openSheet">
        {{ formatPrice(amount) }} 결제하기
      </AppButton>
    </div>

    <TestPaymentSheet
      v-if="isPayable"
      v-model:open="isSheetOpen"
      :amount="amount"
      :loading="isPaying"
      :error-message="sheetError"
      @submit="pay"
    />
  </main>
</template>
