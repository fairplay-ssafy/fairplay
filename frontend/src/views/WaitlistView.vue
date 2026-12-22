<script setup lang="ts">
import { computed, nextTick, ref, useTemplateRef, watch } from 'vue'

import { ApiError } from '@/api/types'
import { cancelWaitlist, getMyWaitlists } from '@/api/waitlist'
import AppButton from '@/components/common/AppButton.vue'
import AppHeader from '@/components/common/AppHeader.vue'
import ConfirmModal from '@/components/common/ConfirmModal.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import WaitlistItem from '@/components/waitlist/WaitlistItem.vue'
import { POLLING_INTERVAL_MS, usePolling } from '@/composables/usePolling'
import { useToastStore } from '@/stores/useToastStore'

const toast = useToastStore()
const { data, error, refresh } = usePolling(getMyWaitlists, POLLING_INTERVAL_MS)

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

    <div v-else-if="data" class="flex flex-col gap-(--fp-space-12) p-(--fp-space-20)">
      <p ref="summary" tabindex="-1" class="type-body-s-strong text-(--fp-text-primary)">
        대기 중 {{ data.activeCount }}건 · 최대 {{ data.limit }}건
      </p>
      <ul class="flex flex-col gap-(--fp-space-12)">
        <li v-for="item in data.items" :key="item.waitlistId">
          <WaitlistItem :item="item" @cancel="openModal(item.waitlistId)" />
        </li>
      </ul>
      <p class="type-caption break-keep text-(--fp-text-secondary)">
        대기를 등록한 시각 순서예요. 앞사람이 취소하면 1순위에게 자리가 자동으로 잡히고, 기한 안에
        결제하지 않으면 다음 순번으로 넘어가요.
      </p>
    </div>

    <ConfirmModal
      v-model:open="isModalOpen"
      title="대기를 취소할까요?"
      :description="`지금 순번(${targetRank}번)이 사라지고, 다시 등록하면 맨 뒤로 가요.`"
      confirm-label="대기 취소"
      :loading="isCancelling"
      @confirm="cancel"
    />
  </main>
</template>
