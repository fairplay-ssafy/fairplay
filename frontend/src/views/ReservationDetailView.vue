<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { getMyReservation } from '@/api/reservation'
import type { MyReservationDetailResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import ReservationInfoCard from '@/components/reservation/ReservationInfoCard.vue'
import { useToastStore } from '@/stores/useToastStore'
import { formatMonthDayTime, formatSlotPeriod } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const toast = useToastStore()

const reservationId = computed(() => Number(route.params.reservationId))

const reservation = shallowRef<MyReservationDetailResponse | null>(null)
const errorMessage = ref<string | null>(null)
const isSharing = ref(false)
/** 취소 확인 모달을 열지. 모달과 취소 요청은 #61에서 붙인다 */
const isCancelConfirmOpen = ref(false)

// 가장 최근 요청의 번호. 다른 예약으로 옮긴 뒤 늦게 온 응답은 버린다
let latestRequest = 0

/** 상세는 한 번만 조회한다. 취소 가능 여부(cancellable)도 이 응답을 따른다 */
async function load(id: number): Promise<void> {
  const request = ++latestRequest
  reservation.value = null
  errorMessage.value = null
  try {
    const result = await getMyReservation(id)
    if (request !== latestRequest) return
    if (result.status === 'HELD') {
      // 결제 기한이 살아 있는 예약은 결제 화면에서 본다
      void router.replace({ name: 'payment', params: { reservationId: result.reservationId } })
      return
    }
    reservation.value = result
  } catch (reason) {
    if (request !== latestRequest) return
    errorMessage.value = reason instanceof Error ? reason.message : String(reason)
  }
}

// 같은 화면에서 예약 번호만 바뀌어도(/reservations/1 → /reservations/2) 다시 조회한다
watch(reservationId, (id) => void load(id), { immediate: true })

/** 상태별 제목·부제. #61에서 취소 완료 문구가 여기에 더해진다 */
const heading = computed<{ title: string; subtitle: string | null } | null>(() => {
  switch (reservation.value?.status) {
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

const isConfirmed = computed(() => reservation.value?.status === 'CONFIRMED')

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
        <StatusBadge :status="reservation.status" />
        <template v-if="heading">
          <h2 class="type-title-m mt-(--fp-space-8) text-(--fp-text-primary)">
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

      <ReservationInfoCard
        class="mt-(--fp-space-24)"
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
      class="mt-auto flex flex-col gap-(--fp-space-12) px-(--fp-space-20) pt-(--fp-space-32) pb-(--fp-space-20)"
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
  </main>
</template>
