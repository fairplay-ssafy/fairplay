<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { createPayment, getPayment } from '@/api/payment'
import { abandonReservation, getMyReservation } from '@/api/reservation'
import {
  ApiError,
  type ErrorCode,
  type PaymentDetailResponse,
  type PaymentExpiredData,
  type PaymentScenario,
} from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import ConfirmModal from '@/components/common/ConfirmModal.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import LateRefundResult from '@/components/payment/LateRefundResult.vue'
import PaymentExpiredResult from '@/components/payment/PaymentExpiredResult.vue'
import PaymentPendingResult from '@/components/payment/PaymentPendingResult.vue'
import TestPaymentSheet from '@/components/payment/TestPaymentSheet.vue'
import MissedOfferResult from '@/components/reservation/MissedOfferResult.vue'
import { useCountdown } from '@/composables/useCountdown'
import {
  PAYMENT_POLLING_INTERVAL_MS,
  POLLING_INTERVAL_MS,
  usePolling,
} from '@/composables/usePolling'
import { useSuccessionConfirm } from '@/composables/useSuccessionConfirm'
import { useWaitlistRegistration } from '@/composables/useWaitlistRegistration'
import { useToastStore } from '@/stores/useToastStore'
import { formatPrice, formatSlotPeriod, toSeoulDate } from '@/utils/format'

/**
 * 결제 화면 (Figma Design PAY-a). 유료 HELD 예약을 남은 시간과 함께 보여 주고 테스트 결제창(PAY-b)을 연다.
 * 결제에 실패하면 안내와 다시 결제하기(PAY-d)를, 일반 예약이 기한을 넘기면 만료 안내(PAY-e)를 보여 주고,
 * 일반 예약은 확인(PAY-i) 뒤 포기할 수 있다. 유료 승계 HELD는 배정 안내와 [배정 포기](PAY-g)를 함께 보여 주고,
 * 이 화면에서 결제 기한을 넘긴 유료 승계 예약은 승계 기한 초과 안내(PAY-h)를 보여 준다 (#55).
 * 처음부터 만료 상태로 들어온 승계 예약은 넘어간 자리 화면(NOTI b)을 보여 주고,
 * 그 밖의 HELD가 아닌 예약은 상세로 보낸다.
 * 무료 승계 HELD는 결제 UI 없이 남은 수락 시간과 [예약 확정]을 보여 주고, 수락하면 확정 상세로 간다 (#178)
 * 결과를 기다리는 결제(PENDING)가 있으면 응답 지연 안내(PAY-c)를 보여 주며 2초마다 결제 상태를 조회하고,
 * 승인되면 확정 상세로, 기한이 지난 뒤 승인돼 자동 환불되면 환불 안내(PAY-f)로 바꾼다 (#54).
 * 화면 우선순위: 조회 오류 → PAY-f → PAY-c → NOTI b → PAY-e/h → HELD(PAY-a/d/g, 무료 승계)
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
/**
 * 결과를 기다리는 결제의 번호 (PAY-c). 예약이 HELD이거나, 기한이 지나 EXPIRED가 됐어도 결제가 PENDING이면
 * 늦은 승인이 환불로 끝날 때까지 기다린다 (#54 계획 5번)
 */
const awaitingPaymentId = computed(() => {
  const detail = reservation.value
  const payment = detail?.latestPayment
  if (!detail || payment?.status !== 'PENDING') return null
  return detail.status === 'HELD' || detail.status === 'EXPIRED' ? payment.paymentId : null
})
/**
 * 기한이 지난 뒤 승인이 와 자동 환불된 예약 (PAY-f). 일반·승계 모두 넘어간 자리·만료 안내보다 먼저 보여 준다.
 * 만료 Scheduler(5초)보다 지연 결제 처리가 먼저 돌면 잠깐 HELD + REFUNDED가 되는데, HELD에서 REFUNDED가 되는 길도
 * 늦은 승인 환불뿐이라 같은 화면으로 본다(취소 환불은 CANCELLED)
 */
const lateRefund = computed(() => {
  const detail = reservation.value
  const isRefundable = detail?.status === 'EXPIRED' || detail?.status === 'HELD'
  return isRefundable && detail?.latestPayment?.status === 'REFUNDED' ? detail : null
})
/** PAY-f·PAY-c를 그리는 중. 이때는 아래의 만료 안내·넘어간 자리·결제 UI를 그리지 않는다 */
const isPaymentResultScreen = computed(
  () => lateRefund.value !== null || awaitingPaymentId.value !== null,
)
/**
 * 이 화면에서 지금 예약의 HELD를 본 적이 있다. 결제 기한을 지켜보다 만료된 승계 예약(PAY-h)과
 * 처음부터 만료로 들어온 승계 예약(NOTI b)을 가른다. 예약 번호가 바뀌면 지운다
 */
const sawHeld = ref(false)
/** 결제할 금액. 무료(0원)면 결제 UI를 그리지 않는다 */
const amount = computed(() => reservation.value?.slot.price ?? 0)
const isPayable = computed(
  () => isHeld.value && amount.value > 0 && awaitingPaymentId.value === null,
)
/** 무료 승계 HELD. 결제 대신 기한 안에 수락만 한다 (docs/api-spec.md 5번 confirm) */
const isFreeSucceeding = computed(
  () => isHeld.value && amount.value === 0 && reservation.value?.type === 'SUCCESSION',
)
/** 마지막 결제가 실패했다. 자리는 그대로라 기한 안에 다시 결제할 수 있다 (PAY-d) */
const isPaymentFailed = computed(
  () => isPayable.value && reservation.value?.latestPayment?.status === 'FAILED',
)
/** 유료 승계 HELD (PAY-g). 결제는 일반 예약과 같고, 배정 안내와 [배정 포기]가 붙는다 */
const isPaidSucceeding = computed(() => isPayable.value && reservation.value?.type === 'SUCCESSION')
/** 포기는 유료 HELD에서 보여 준다. 일반은 예약 포기(PAY-i), 승계는 배정 포기(PAY-g) */
const canAbandon = computed(() => isPayable.value)

/** 결제 중 받은 409 PAYMENT_EXPIRED의 서버 message. 조회가 EXPIRED를 돌려주기 전에도 만료 안내를 그린다 */
const expiredMessage = ref<string | null>(null)
/**
 * 기한을 넘겨 자리를 잃은 예약. 일반은 PAY-e, 유료 승계는 PAY-h.
 * 유료 승계는 이 화면에서 HELD를 봤거나 결제 중 409를 받은 경우만 여기서 알리고,
 * 처음부터 만료로 들어오면 넘어간 자리 화면(missedOffer, #77)을 보여 준다. 무료 승계의 수락 기한 만료도 missedOffer다
 */
const expiredReservation = computed(() => {
  const detail = reservation.value
  if (!detail || isPaymentResultScreen.value) return null
  const isTimedOut = detail.status === 'EXPIRED' && detail.closeReason === 'TIMEOUT'
  const isExpiredWhilePaying = detail.status === 'HELD' && expiredMessage.value !== null
  if (detail.type === 'NORMAL') return isTimedOut || isExpiredWhilePaying ? detail : null
  if (detail.slot.price === 0) return null
  const sawDeadline = sawHeld.value || expiredMessage.value !== null
  return (isTimedOut && sawDeadline) || isExpiredWhilePaying ? detail : null
})
/** 유료 승계의 결제(PAY-g)나 기한 초과(PAY-h). 대기 탭에서 들어오므로 뒤로 가기 기본값을 대기 탭으로 둔다 */
const isSuccessionPayment = computed(
  () => isPaidSucceeding.value || expiredReservation.value?.type === 'SUCCESSION',
)
/** 승계받은 자리를 기한 안에 잡지 못해 만료된 예약 중 PAY-h로 알리지 않는 것 (NOTI b) */
const missedOffer = computed(() => {
  const detail = reservation.value
  const isMissed =
    detail?.type === 'SUCCESSION' && detail.status === 'EXPIRED' && detail.closeReason === 'TIMEOUT'
  return isMissed && !expiredReservation.value && !isPaymentResultScreen.value ? detail : null
})

// HELD일 때만 기한을 넘긴다. 0초가 되면 서버 상태를 다시 조회하고, 만료 판단은 응답을 따른다
const expiresAt = computed(() => (isHeld.value ? (reservation.value?.expiresAt ?? null) : null))
const { remainingMs, label: remainingLabel } = useCountdown(expiresAt, {
  onExpire: () => void refresh(),
})

/** 결과를 확인한(PENDING이 끝난) 결제. 예약을 다시 조회하는 사이 2초 조회를 멈춘다 */
const settledPaymentId = ref<number | null>(null)

/** 기다리는 결제가 없으면 null. enabled가 막으므로 실제로는 부르지 않는다 */
function fetchAwaitingPayment(): Promise<PaymentDetailResponse | null> {
  const paymentId = awaitingPaymentId.value
  return paymentId === null ? Promise.resolve(null) : getPayment(paymentId)
}

// PAY-c의 결과 확인 (docs/api-spec.md 5번 GET /api/payments/{paymentId}). 예약 조회와 별개로 2초마다 돌린다.
// 실패해도 토스트 없이 다음 주기에 다시 조회한다 (frontend/AGENTS.md)
const { data: awaitingPayment } = usePolling(fetchAwaitingPayment, PAYMENT_POLLING_INTERVAL_MS, {
  enabled: () =>
    awaitingPaymentId.value !== null && awaitingPaymentId.value !== settledPaymentId.value,
})

// PENDING이 끝나면 멈추고 결과 화면으로: 승인 → 확정 상세, 그 밖(환불 등) → 예약을 다시 조회해 PAY-f 등으로
watch(awaitingPayment, (payment) => {
  if (!payment || payment.status === 'PENDING') return
  if (payment.paymentId !== awaitingPaymentId.value) return
  settledPaymentId.value = payment.paymentId
  if (payment.status === 'APPROVED') {
    void router.replace({
      name: 'reservation-detail',
      params: { reservationId: payment.reservationId },
    })
    return
  }
  void refresh()
})

// 무료 승계 수락. 성공하면 확정 상세로 replace하고, 409·403·404는 토스트 뒤 다시 조회한다
const { confirm, isConfirming } = useSuccessionConfirm(refresh, { navigation: 'replace' })
// PAY-h [이 시간에 다시 대기 등록]. 결과는 토스트로 알리고 화면은 그대로 둔다 (#55 계획 8번)
const { register: registerWaitlist, isRegistering } = useWaitlistRegistration(refresh)

const isSheetOpen = ref(false)
const isPaying = ref(false)
/** 시트를 열어 둔 채 보여 줄 오류 (다시 시도할 수 있는 오류의 서버 message) */
const sheetError = ref<string | null>(null)
/** 결제창을 열 때 만든다. 열려 있는 동안 다시 보내면 같은 키를 써서 결제 시도가 하나만 생긴다 */
let idempotencyKey = ''
// 가장 최근 결제 요청의 번호. 다른 예약으로 옮기면 올려서 늦게 온 응답을 버린다
let latestPayment = 0

const isAbandonConfirmOpen = ref(false)
const isAbandoning = ref(false)
/** 포기에 성공해 시설 화면으로 가는 중. 그 사이 조회가 EXPIRED를 돌려줘도 예약 상세로 보내지 않는다 */
const isAbandoned = ref(false)
// 가장 최근 포기 요청의 번호. 결제 요청 번호와 같은 이유로 둔다
let latestAbandon = 0

/** 포기에서 다시 보내도 결과가 같은 오류. 모달을 닫고 다시 조회한다 (WaitlistView 배정 포기와 같은 목록, adr/61) */
const FINAL_ABANDON_ERRORS: ErrorCode[] = [
  'INVALID_STATE',
  'PAYMENT_IN_PROGRESS',
  'FORBIDDEN',
  'NOT_FOUND',
]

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
  expiredMessage.value = null
  latestAbandon++
  isAbandoning.value = false
  isAbandonConfirmOpen.value = false
  isAbandoned.value = false
  sawHeld.value = false
  settledPaymentId.value = null
  void refresh()
})

// 결제할 수 없는 상태(확정·취소·만료)면 결제 화면 대신 예약 상세를 보여 준다.
// 일반 예약의 기한 만료와 넘어간 자리(승계 만료)는 이 화면에서 알린다
watch(reservation, (detail) => {
  if (detail?.status === 'HELD') sawHeld.value = true
  if (
    detail &&
    detail.status !== 'HELD' &&
    !expiredReservation.value &&
    !missedOffer.value &&
    !isPaymentResultScreen.value &&
    !isAbandoned.value
  ) {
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
    // FAILED·PENDING: 자리는 그대로다. 다시 조회한 latestPayment로 실패 안내(PAY-d)나 응답 지연 안내(PAY-c)를 그린다
    void refresh()
  } catch (reason) {
    if (request !== latestPayment) return
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    const message = reason instanceof Error ? reason.message : String(reason)
    if (
      reason instanceof ApiError &&
      reason.code === 'PAYMENT_EXPIRED' &&
      isPaymentExpiredData(reason.data)
    ) {
      // 토스트 규칙의 예외: 만료 안내가 배너로 알리므로 토스트를 띄우지 않는다. 일반(PAY-e)은 같은 서버 message를,
      // 승계(PAY-h)는 명세의 승계 문구를 배너로 보여 준다 (#53·#55 계획)
      isSheetOpen.value = false
      expiredMessage.value = message
      void refresh()
      return
    }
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

function isPaymentExpiredData(data: unknown): data is PaymentExpiredData {
  return (
    typeof data === 'object' &&
    data !== null &&
    'type' in data &&
    (data.type === 'NORMAL' || data.type === 'SUCCESSION')
  )
}

function openAbandonConfirm(): void {
  isAbandonConfirmOpen.value = true
}

async function abandon(): Promise<void> {
  const detail = reservation.value
  if (!detail || isAbandoning.value) return
  const id = detail.reservationId
  const request = ++latestAbandon
  isAbandoning.value = true
  try {
    await abandonReservation(id)
    if (request !== latestAbandon) return
    isAbandoned.value = true
    isAbandonConfirmOpen.value = false
    if (detail.type === 'SUCCESSION') {
      // 배정 포기는 대기 탭으로 돌아간다 (#55 계획 7번)
      void router.replace({ name: 'waitlists' })
      return
    }
    // 성공 토스트 없이 같은 시설의 그 날짜로 돌아가 다른 시간을 고르게 한다 (#53 계획)
    void router.replace({
      name: 'facility-detail',
      params: { facilityId: detail.slot.facilityId },
      query: { date: toSeoulDate(Date.parse(detail.slot.startAt)) },
    })
  } catch (reason) {
    if (request !== latestAbandon) return
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    const message = reason instanceof Error ? reason.message : String(reason)
    if (reason instanceof ApiError && FINAL_ABANDON_ERRORS.includes(reason.code)) {
      // ConfirmModal 규칙(실패 시 열어 둠)의 예외: 다시 눌러도 같은 409라 닫고 최신 상태를 보여 준다
      // (ReservationDetailView 취소와 같은 처리, adr/61). 버튼이 사라지면 만료 안내가 포커스를 받는다
      isAbandonConfirmOpen.value = false
      toast.error(message)
      void refresh()
      return
    }
    // 500·네트워크: 다시 시도할 수 있어 모달을 열어 둔 채 알린다
    toast.error(message)
  } finally {
    if (request === latestAbandon) isAbandoning.value = false
  }
}
</script>

<template>
  <!-- PAY-c는 내 예약, PAY-f는 알림(REFUNDED 알림에서 들어온다)으로 돌아간다 (Figma Design 뒤로 가기 연결) -->
  <NavHeader
    :title="missedOffer ? '알림' : isFreeSucceeding ? '예약 확정' : '결제'"
    :fallback="
      lateRefund || missedOffer
        ? '/notifications'
        : awaitingPaymentId !== null
          ? '/reservations'
          : isSuccessionPayment
            ? '/waitlists'
            : '/reservations'
    "
  />

  <main
    v-if="!reservation && error"
    class="flex flex-1 items-center justify-center p-(--fp-space-20)"
  >
    <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
      {{ error.message }}
    </p>
  </main>

  <LateRefundResult v-else-if="lateRefund" :reservation="lateRefund" />
  <PaymentPendingResult
    v-else-if="reservation && awaitingPaymentId !== null"
    :reservation="reservation"
    :remaining-ms="remainingMs"
    :remaining-label="remainingLabel"
  />
  <MissedOfferResult v-else-if="missedOffer" :reservation="missedOffer" />
  <PaymentExpiredResult
    v-else-if="expiredReservation"
    :reservation="expiredReservation"
    :message="expiredMessage"
    :registering="isRegistering(expiredReservation.slot.slotId)"
    @register="registerWaitlist(expiredReservation.slot.slotId)"
  />

  <main v-else-if="reservation && isHeld" class="flex flex-1 flex-col">
    <div class="flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-20)">
      <!-- 승계 배정 안내 (PAY-g). 결제에 실패하면 실패 안내만 보여 준다 (#55 계획 5번) -->
      <p
        v-if="isPaidSucceeding && !isPaymentFailed"
        class="type-body-s-strong rounded-(--fp-radius-lg) bg-(--fp-brand-subtle) px-(--fp-space-16) py-(--fp-space-16) break-keep text-(--fp-text-brand)"
      >
        대기 1순위로 자리가 배정됐어요
      </p>
      <!-- 결제 실패는 200 응답이라 서버 message가 없어 Design(PAY-d) 문구를 쓴다.
           다시 조회한 뒤 새로 붙는 배너라 role="status"는 스크린리더가 놓칠 수 있어 alert로 둔다 -->
      <p
        v-if="isPaymentFailed"
        role="alert"
        class="type-body-s rounded-(--fp-radius-md) bg-(--fp-feedback-danger-subtle) px-(--fp-space-16) py-(--fp-space-12) break-keep text-(--fp-text-danger)"
      >
        결제에 실패했어요. 자리는 그대로예요. 기한 안에 다시 결제할 수 있어요
      </p>

      <section
        v-if="isPayable || isFreeSucceeding"
        class="flex flex-col items-center rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-20) text-center break-keep"
        aria-label="남은 시간"
      >
        <!-- 무료 승계는 결제가 아니라 수락이라 "결제 대기" 앞말을 빼고 만료 문구를 바꾼다 -->
        <TimerChip
          :remaining-ms="remainingMs"
          :compact="isFreeSucceeding"
          :expired-label="isFreeSucceeding ? '수락 기한 지남' : undefined"
        />
        <!-- 칩이 같은 시간을 읽어 주므로 큰 숫자는 스크린리더에서 뺀다.
             type-*의 font가 tabular-nums를 초기화하므로 숫자는 안쪽 요소로 감싼다 -->
        <p class="type-display-timer mt-(--fp-space-8) text-(--fp-text-primary)" aria-hidden="true">
          <span class="tabular-nums">{{ remainingLabel }}</span>
        </p>
        <p class="type-caption mt-(--fp-space-8) text-(--fp-text-secondary)">
          {{ isFreeSucceeding ? '이 시간 안에 확정해 주세요' : '이 시간 안에 결제하면 확정돼요' }}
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
      v-if="isPayable"
      class="mt-auto flex flex-col gap-(--fp-space-8) px-(--fp-space-20) pt-(--fp-space-32)"
      :class="canAbandon ? 'pb-(--fp-space-8)' : 'pb-(--fp-space-20)'"
    >
      <!-- 다시 결제할 때도 결제창을 열 때마다 새 멱등 키를 만든다(openSheet) -->
      <AppButton class="w-full" :loading="isPaying" @click="openSheet">
        <template v-if="isPaymentFailed">다시 결제하기</template>
        <template v-else>{{ formatPrice(amount) }} 결제하기</template>
      </AppButton>
      <!-- Design(PAY-d·i)이 CTA 아래 글자 링크라 AppButton이 아닌 글자 버튼으로 그린다 -->
      <button
        v-if="canAbandon"
        type="button"
        class="focus-ring type-body-s flex min-h-[44px] cursor-pointer items-center justify-center self-center rounded-(--fp-radius-md) px-(--fp-space-16) text-(--fp-text-secondary) disabled:cursor-default"
        :disabled="isPaying"
        @click="openAbandonConfirm"
      >
        {{ isPaidSucceeding ? '배정 포기' : '예약 포기' }}
      </button>
    </div>

    <div
      v-if="isFreeSucceeding"
      class="mt-auto px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)"
    >
      <AppButton
        class="w-full"
        :loading="isConfirming(reservation.reservationId)"
        @click="confirm(reservation.reservationId)"
      >
        예약 확정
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

    <!-- 승계 배정 포기는 대기 탭(WaitlistView)과 같은 문구다 (#55 계획 6번) -->
    <ConfirmModal
      v-if="isPaidSucceeding"
      v-model:open="isAbandonConfirmOpen"
      title="배정을 포기할까요?"
      description="포기하면 자리가 다음 순번에게 넘어가요."
      confirm-label="배정 포기"
      :loading="isAbandoning"
      @confirm="abandon"
    />
    <ConfirmModal
      v-else-if="canAbandon"
      v-model:open="isAbandonConfirmOpen"
      title="임시 예약을 포기할까요?"
      description="포기하면 자리와 오늘 예약 한도가 바로 돌아가요."
      confirm-label="포기하기"
      cancel-label="계속 결제하기"
      :loading="isAbandoning"
      @confirm="abandon"
    />
  </main>
</template>
