<script setup lang="ts">
import { computed, nextTick, ref, useTemplateRef, watch } from 'vue'

import { abandonReservation } from '@/api/reservation'
import { ApiError, type ErrorCode } from '@/api/types'
import { cancelWaitlist, getMyWaitlists } from '@/api/waitlist'
import AppButton from '@/components/common/AppButton.vue'
import AppHeader from '@/components/common/AppHeader.vue'
import ConfirmModal from '@/components/common/ConfirmModal.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import WaitlistItem from '@/components/waitlist/WaitlistItem.vue'
import { formatRemaining, useCountdown } from '@/composables/useCountdown'
import { POLLING_INTERVAL_MS, usePolling } from '@/composables/usePolling'
import { useSuccessionConfirm } from '@/composables/useSuccessionConfirm'
import { isFreeSuccession } from '@/constants/statusLabels'
import { useToastStore } from '@/stores/useToastStore'

const toast = useToastStore()
const { data, error, refresh } = usePolling(getMyWaitlists, POLLING_INTERVAL_MS)
// 무료 승계 [예약 확정]. 항목 버튼과 하단 CTA가 같은 예약이면 함께 막힌다
const { confirm, isConfirming } = useSuccessionConfirm(refresh)

// 서버가 OFFERED를 맨 위에 기한 순으로 준다
const offered = computed(() => data.value?.items.filter((item) => item.status === 'OFFERED') ?? [])
const waiting = computed(() => data.value?.items.filter((item) => item.status === 'WAITING') ?? [])

const nextOffer = computed(() => offered.value[0] ?? null)
const expiresAt = computed(() => nextOffer.value?.expiresAt ?? null)
const { remainingMs } = useCountdown(expiresAt, { onExpire: () => void refresh() })

/** 0초인데 서버가 아직 OFFERED면 배너와 CTA를 숨기고 다음 polling을 따른다 */
const deadline = computed(() => {
  const offer = nextOffer.value
  if (!offer || remainingMs.value < 1000) return null
  const time = formatRemaining(remainingMs.value)
  const isFree = isFreeSuccession({ type: 'SUCCESSION', slot: offer.slot })
  return {
    reservationId: offer.reservationId,
    isFree,
    banner: `대기했던 자리가 잡혔어요. ${time} 안에 ${isFree ? '확정해 주세요' : '결제하면 확정돼요'}`,
    action: `${isFree ? '예약 확정' : '결제하러 가기'} · ${time} 남음`,
  }
})

/** 모달의 대상. 순번은 polling으로 바뀌므로 번호만 저장하고 최신 data에서 읽는다 */
const targetId = ref<number | null>(null)
const isCancelling = ref(false)
/** 요청 중에 항목이 목록에서 사라져도 문구가 비지 않게 마지막 순번을 남긴다 */
const targetRank = ref<number | null>(null)
const summaryRef = useTemplateRef<HTMLElement>('summary')
const emptyRef = useTemplateRef<HTMLElement>('empty')

const target = computed(
  () => data.value?.items.find((item) => item.waitlistId === targetId.value) ?? null,
)

const isModalOpen = computed({
  get: () => targetId.value !== null,
  set: (open: boolean) => {
    if (!open) targetId.value = null
  },
})

const abandonTargetId = ref<number | null>(null)
const isAbandoning = ref(false)
const abandonTarget = computed(
  () => offered.value.find((item) => item.waitlistId === abandonTargetId.value) ?? null,
)
const isAbandonModalOpen = computed({
  get: () => abandonTargetId.value !== null,
  set: (open: boolean) => {
    if (!open) abandonTargetId.value = null
  },
})

/** 모달이 닫히고 누른 버튼이 사라졌으면 포커스를 건수 줄이나 빈 상태로 옮긴다 */
async function restoreFocus(): Promise<void> {
  await nextTick()
  // 닫히는 전환 동안에는 포커스가 inert가 된 모달 안에 남아 있을 수 있다
  const active = document.activeElement
  if (active && active !== document.body && !active.closest('[inert]')) return
  const fallback = summaryRef.value ?? emptyRef.value
  fallback?.focus({ preventScroll: true })
}

function closeModal(): void {
  targetId.value = null
  void restoreFocus()
}

// 대상이 사라지거나 자리가 배정되면 취소할 것이 없다. 요청 중이면 응답 처리에 맡긴다
watch([target, isCancelling], ([item, cancelling]) => {
  if (item?.status === 'WAITING') targetRank.value = item.rank
  else if (targetId.value !== null && !cancelling) closeModal()
})

function openModal(waitlistId: number): void {
  targetId.value = waitlistId
}

async function cancel(): Promise<void> {
  const id = targetId.value
  if (id === null || isCancelling.value) return
  isCancelling.value = true
  try {
    await cancelWaitlist(id)
    await refresh()
    closeModal()
  } catch (reason) {
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    if (reason instanceof ApiError && reason.code === 'INVALID_STATE') {
      closeModal()
      toast.error(reason.message)
      await refresh()
      void restoreFocus()
      return
    }
    toast.error(reason instanceof Error ? reason.message : String(reason))
  } finally {
    isCancelling.value = false
  }
}

function closeAbandonModal(): void {
  abandonTargetId.value = null
  void restoreFocus()
}

// 만료 등으로 대상이 사라지면 모달을 닫는다. 요청 중이면 응답 처리에 맡긴다
watch([abandonTarget, isAbandoning], ([item, abandoning]) => {
  if (!item && abandonTargetId.value !== null && !abandoning) closeAbandonModal()
})

/** 다시 보내도 결과가 같은 오류. 모달을 닫고 다시 조회한다 (adr/61) */
const FINAL_ABANDON_ERRORS: ErrorCode[] = [
  'INVALID_STATE',
  'PAYMENT_IN_PROGRESS',
  'FORBIDDEN',
  'NOT_FOUND',
]

async function abandon(): Promise<void> {
  const item = abandonTarget.value
  if (!item || isAbandoning.value) return
  isAbandoning.value = true
  try {
    await abandonReservation(item.reservationId)
    await refresh()
    closeAbandonModal()
  } catch (reason) {
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    if (reason instanceof ApiError && FINAL_ABANDON_ERRORS.includes(reason.code)) {
      closeAbandonModal()
      toast.error(reason.message)
      await refresh()
      void restoreFocus()
      return
    }
    toast.error(reason instanceof Error ? reason.message : String(reason))
  } finally {
    isAbandoning.value = false
  }
}
</script>

<template>
  <AppHeader title="대기" />

  <main class="flex flex-1 flex-col">
    <div v-if="!data && error" class="flex flex-1 items-center justify-center p-(--fp-space-20)">
      <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
        {{ error.message }}
      </p>
    </div>

    <div
      v-else-if="data && data.items.length === 0"
      ref="empty"
      tabindex="-1"
      class="flex flex-1 items-center justify-center py-(--fp-space-40)"
    >
      <EmptyState
        icon="clock"
        title="대기 중인 슬롯이 없어요"
        description="마감된 슬롯에서 [대기 등록]을 누르면 순서대로 자리를 받을 수 있어요"
      >
        <AppButton variant="secondary" size="medium" :to="{ name: 'home' }">
          시설 찾아보기
        </AppButton>
      </EmptyState>
    </div>

    <template v-else-if="data">
      <div class="flex flex-col gap-(--fp-space-12) p-(--fp-space-20)">
        <!-- 매초 바뀌므로 role="alert"·aria-live를 붙이지 않는다 -->
        <p
          v-if="deadline"
          class="type-body-s-strong rounded-(--fp-radius-md) bg-(--fp-status-pending-bg) px-(--fp-space-16) py-(--fp-space-12) break-keep text-(--fp-status-pending-fg)"
        >
          {{ deadline.banner }}
        </p>
        <p ref="summary" tabindex="-1" class="type-body-s-strong text-(--fp-text-primary)">
          대기 중 {{ data.activeCount }}건 · 최대 {{ data.limit }}건
        </p>
        <ul v-if="offered.length > 0" class="flex flex-col gap-(--fp-space-12)">
          <li v-for="item in offered" :key="item.waitlistId">
            <WaitlistItem
              :item="item"
              :confirming="isConfirming(item.reservationId)"
              @abandon="abandonTargetId = item.waitlistId"
              @confirm="confirm(item.reservationId)"
            />
          </li>
        </ul>
        <h2
          v-if="offered.length > 0 && waiting.length > 0"
          class="type-body-s-strong mt-(--fp-space-8) text-(--fp-text-primary)"
        >
          다른 대기
        </h2>
        <ul v-if="waiting.length > 0" class="flex flex-col gap-(--fp-space-12)">
          <li v-for="item in waiting" :key="item.waitlistId">
            <WaitlistItem :item="item" @cancel="openModal(item.waitlistId)" />
          </li>
        </ul>
        <p class="type-caption break-keep text-(--fp-text-secondary)">
          대기를 등록한 시각 순서예요. 앞사람이 취소하면 1순위에게 자리가 자동으로 잡히고, 기한 안에
          결제하지 않으면 다음 순번으로 넘어가요.
        </p>
      </div>
      <!-- TabBar(높이 65px) 바로 위에 붙인다 -->
      <div
        v-if="deadline"
        class="sticky bottom-[65px] mt-auto border-t border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-12)"
      >
        <AppButton
          v-if="deadline.isFree"
          class="w-full"
          :loading="isConfirming(deadline.reservationId)"
          @click="confirm(deadline.reservationId)"
        >
          {{ deadline.action }}
        </AppButton>
        <AppButton
          v-else
          class="w-full"
          :to="{ name: 'payment', params: { reservationId: deadline.reservationId } }"
        >
          {{ deadline.action }}
        </AppButton>
      </div>
    </template>

    <ConfirmModal
      v-model:open="isModalOpen"
      title="대기를 취소할까요?"
      :description="`지금 순번(${targetRank}번)이 사라지고, 다시 등록하면 맨 뒤로 가요.`"
      confirm-label="대기 취소"
      :loading="isCancelling"
      @confirm="cancel"
    />
    <ConfirmModal
      v-model:open="isAbandonModalOpen"
      title="배정을 포기할까요?"
      description="포기하면 자리가 다음 순번에게 넘어가요."
      confirm-label="배정 포기"
      :loading="isAbandoning"
      @confirm="abandon"
    />
  </main>
</template>
