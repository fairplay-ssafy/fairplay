<script setup lang="ts">
import { computed, nextTick, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { cancelReservation, getMyReservation } from '@/api/reservation'
import {
  ApiError,
  type CancelReservationResponse,
  type MyReservationDetailResponse,
} from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import ConfirmModal from '@/components/common/ConfirmModal.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ReservationInfoCard from '@/components/reservation/ReservationInfoCard.vue'
import { useToastStore } from '@/stores/useToastStore'
import { formatMonthDayTime, formatPrice, formatSlotPeriod } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const toast = useToastStore()

const reservationId = computed(() => Number(route.params.reservationId))

const reservation = shallowRef<MyReservationDetailResponse | null>(null)
const errorMessage = ref<string | null>(null)
const isSharing = ref(false)
const isCancelConfirmOpen = ref(false)
const isCancelling = ref(false)
/**
 * 이 화면에서 방금 취소한 결과. 넘김 안내와 환불 문구는 이 응답으로만 그린다.
 * 새로고침하면 사라지고, 그때 CANCELLED는 상세 응답만으로 보여 준다
 */
const cancelResult = shallowRef<CancelReservationResponse | null>(null)
const titleRef = useTemplateRef<HTMLElement>('title')

// 가장 최근 요청의 번호. 다른 예약으로 옮긴 뒤 늦게 온 응답은 버린다
let latestRequest = 0
// 가장 최근 취소 요청의 번호. 다른 예약으로 옮기면 올려서 늦게 온 취소 응답을 버린다
let latestCancel = 0

/**
 * 상세를 조회한다. 취소 가능 여부(cancellable)도 이 응답을 따른다.
 * keep: 취소 뒤 다시 조회할 때 화면을 비우지 않는다 (깜빡임 방지)
 */
async function load(id: number, { keep = false }: { keep?: boolean } = {}): Promise<void> {
  const request = ++latestRequest
  if (!keep) {
    reservation.value = null
    errorMessage.value = null
  }
  try {
    const result = await getMyReservation(id)
    if (request !== latestRequest) return
    if (result.status === 'HELD') {
      // 결제 기한이 살아 있는 예약은 결제 화면에서 본다
      void router.replace({ name: 'payment', params: { reservationId: result.reservationId } })
      return
    }
    reservation.value = result
    errorMessage.value = null
  } catch (reason) {
    if (request !== latestRequest) return
    // 취소는 이미 성공했으므로 다시 조회가 실패해도 완료 화면을 오류 화면으로 바꾸지 않는다
    if (keep && cancelResult.value) return
    errorMessage.value = reason instanceof Error ? reason.message : String(reason)
  }
}

// 같은 화면에서 예약 번호만 바뀌어도(/reservations/1 → /reservations/2) 다시 조회한다
watch(
  reservationId,
  (id) => {
    latestCancel++
    isCancelling.value = false
    isCancelConfirmOpen.value = false
    cancelResult.value = null
    void load(id)
  },
  { immediate: true },
)

/** 화면에 보일 상태. 방금 취소했으면 다시 조회가 끝나기 전에도 취소 응답의 상태를 쓴다 */
const displayStatus = computed(() => cancelResult.value?.status ?? reservation.value?.status)

/** 상태별 제목·부제 */
const heading = computed<{ title: string; subtitle: string | null } | null>(() => {
  switch (displayStatus.value) {
    case 'CONFIRMED':
      return {
        title: '예약이 확정됐어요',
        subtitle: '이 화면을 캡처해서 동호회 단톡방에 공유해 보세요',
      }
    case 'CANCELLED':
      return { title: '예약을 취소했어요', subtitle: null }
    default:
      return null
  }
})

const isConfirmed = computed(() => displayStatus.value === 'CONFIRMED')
const isCancelled = computed(() => displayStatus.value === 'CANCELLED')

/** 무료(승인 결제 없음)면 환불 줄을 빼고 넘김 안내만 남긴다 */
const cancelDescription = computed(() =>
  reservation.value?.latestPayment?.status === 'APPROVED'
    ? '취소한 자리는 대기 1순위에게 넘어가요.\n이용료는 결제한 수단으로 환불돼요.'
    : '취소한 자리는 대기 1순위에게 넘어가요.',
)

/** 취소 응답의 handOver별 안내 (RESV-e, RESV-h) */
const handOverMessage = computed(() => {
  switch (cancelResult.value?.handOver) {
    case 'WAITLIST':
      return '자리는 대기 1순위에게 넘어가요'
    case 'OPEN':
      return '대기자가 없어서 다른 사람이 예약할 수 있게 열렸어요'
    default:
      return null
  }
})

/** 공유·복사할 요약. 카드의 시설·일시·코트·예약 번호를 줄바꿈으로 잇는다 */
function buildSummary(detail: MyReservationDetailResponse): string {
  return [
    detail.slot.facilityName,
    `일시 ${formatSlotPeriod(detail.slot.startAt, detail.slot.endAt)}`,
    `코트 ${detail.slot.spaceName}`,
    `예약 번호 ${detail.reservationNo}`,
  ].join('\n')
}

/** Web Share API로 공유하고, 지원하지 않거나 실패하면 요약과 링크를 클립보드에 복사한다 */
async function share(): Promise<void> {
  const detail = reservation.value
  if (!detail || isSharing.value) return
  const text = buildSummary(detail)
  const url =
    window.location.origin +
    router.resolve({ name: 'reservation-detail', params: { reservationId: detail.reservationId } })
      .href

  isSharing.value = true
  try {
    if (typeof navigator.share === 'function') {
      try {
        await navigator.share({ title: `${detail.slot.facilityName} 예약`, text, url })
        return
      } catch (reason) {
        // 사용자가 공유 창을 닫은 것이라 아무것도 하지 않는다
        if (reason instanceof DOMException && reason.name === 'AbortError') return
      }
    }
    try {
      await navigator.clipboard.writeText(`${text}\n${url}`)
      toast.success('예약 정보를 복사했어요')
    } catch {
      // 복사까지 실패하면 따로 알리지 않는다 (계획: 실패는 표시 없음)
    }
  } finally {
    isSharing.value = false
  }
}

function openCancelConfirm(): void {
  isCancelConfirmOpen.value = true
}

/** 모달이 닫히고 누른 버튼이 사라질 수 있어 포커스를 제목으로 옮긴다 (OverlayBase의 복귀 뒤에 실행) */
async function focusTitle(): Promise<void> {
  await nextTick()
  titleRef.value?.focus({ preventScroll: true })
}

async function cancel(): Promise<void> {
  const detail = reservation.value
  if (!detail || isCancelling.value) return
  const id = detail.reservationId
  const request = ++latestCancel
  isCancelling.value = true
  try {
    const result = await cancelReservation(id)
    if (request !== latestCancel) return
    cancelResult.value = result
    isCancelConfirmOpen.value = false
    void focusTitle()
    void load(id, { keep: true })
  } catch (reason) {
    if (request !== latestCancel) return
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    const message = reason instanceof Error ? reason.message : String(reason)
    if (
      reason instanceof ApiError &&
      (reason.code === 'CANCEL_DEADLINE_PASSED' || reason.code === 'INVALID_STATE')
    ) {
      // ConfirmModal 규칙(실패 시 열어 둠)의 예외: 다시 눌러도 같은 409라 닫고 최신 상태를 보여 준다 (#61 사용자 확인)
      isCancelConfirmOpen.value = false
      toast.error(message)
      void focusTitle()
      void load(id, { keep: true })
      return
    }
    toast.error(message)
  } finally {
    if (request === latestCancel) isCancelling.value = false
  }
}
</script>

<template>
  <NavHeader title="예약 상세" fallback="/reservations" />

  <main v-if="errorMessage" class="flex flex-1 items-center justify-center p-(--fp-space-20)">
    <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
      {{ errorMessage }}
    </p>
  </main>

  <main v-else-if="reservation" class="flex flex-1 flex-col">
    <div class="px-(--fp-space-20) pt-(--fp-space-24)">
      <div class="flex flex-col items-center text-center break-keep">
        <StatusBadge :status="displayStatus ?? reservation.status" />
        <template v-if="heading">
          <h2
            ref="title"
            tabindex="-1"
            class="type-title-m mt-(--fp-space-8) text-(--fp-text-primary) outline-none"
          >
            {{ heading.title }}
          </h2>
          <p
            v-if="heading.subtitle"
            class="type-caption mt-(--fp-space-8) text-(--fp-text-secondary)"
          >
            {{ heading.subtitle }}
          </p>
        </template>
      </div>

      <template v-if="cancelResult">
        <p
          v-if="handOverMessage"
          class="type-body-s-strong mt-(--fp-space-16) rounded-(--fp-radius-md) bg-(--fp-brand-subtle) px-(--fp-space-16) py-(--fp-space-16) break-keep text-(--fp-text-brand)"
        >
          {{ handOverMessage }}
        </p>
        <p
          v-if="cancelResult.refundAmount > 0"
          class="type-caption mt-(--fp-space-16) break-keep text-(--fp-text-secondary)"
        >
          {{ formatPrice(cancelResult.refundAmount) }}은 결제한 수단으로 환불돼요. 환불 상태는 지난
          탭에서 볼 수 있어요
        </p>
      </template>

      <ReservationInfoCard
        :class="cancelResult ? 'mt-(--fp-space-16)' : 'mt-(--fp-space-24)'"
        :reservation-slot="reservation.slot"
        :holder-name="reservation.holderName"
        :reservation-no="reservation.reservationNo"
      />

      <template v-if="isConfirmed">
        <p
          v-if="reservation.cancellable"
          class="type-caption mt-(--fp-space-24) text-(--fp-text-secondary)"
        >
          이용 1시간 전까지 취소할 수 있어요.
        </p>
        <p
          v-else
          class="type-body-s-strong mt-(--fp-space-16) rounded-(--fp-radius-md) bg-(--fp-brand-subtle) px-(--fp-space-16) py-(--fp-space-16) text-center break-keep text-(--fp-text-brand)"
        >
          이용 1시간 전부터는 취소할 수 없어요
        </p>
      </template>
    </div>

    <div
      v-if="isConfirmed"
      class="mt-auto flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)"
    >
      <AppButton class="w-full" :loading="isSharing" @click="share">공유하기</AppButton>
      <AppButton
        v-if="reservation.cancellable"
        class="w-full"
        variant="secondary"
        @click="openCancelConfirm"
      >
        예약 취소
      </AppButton>
      <AppButton v-else class="w-full" variant="secondary" disabled>
        취소 마감 ({{ formatMonthDayTime(reservation.cancelDeadline) }})
      </AppButton>
    </div>

    <div
      v-else-if="isCancelled"
      class="mt-auto flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)"
    >
      <AppButton
        class="w-full"
        :to="{ name: 'facility-detail', params: { facilityId: reservation.slot.facilityId } }"
      >
        다른 시간 보기
      </AppButton>
    </div>

    <ConfirmModal
      v-model:open="isCancelConfirmOpen"
      title="예약을 취소할까요?"
      :description="cancelDescription"
      confirm-label="예약 취소"
      :loading="isCancelling"
      @confirm="cancel"
    />
  </main>
</template>
