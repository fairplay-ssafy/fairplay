<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useTemplateRef } from 'vue'
import type { RouteLocationRaw } from 'vue-router'

import type { FacilitySummary } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'

/**
 * 지도 위 결과 시트 (Figma Design SEARCH b·c). 지도를 막지 않으므로 BottomSheet를 쓰지 않는다 (adr/17).
 * 접힘: 선택한 시설 카드, 선택이 없으면 목록. 펼침: 목록과 [지도 보기].
 * 높이를 정하는 기준은 감싸는 요소(position: relative)다. resize는 접혔을 때의 높이를 알린다
 */
const { items, selected, expanded, label, otherDate, detailRoute } = defineProps<{
  items: FacilitySummary[]
  selected: FacilitySummary | null
  expanded: boolean
  /** 검색어나 종목 이름. 없으면 빈 문자열 */
  label: string
  otherDate: boolean
  detailRoute: (item: FacilitySummary) => RouteLocationRaw
}>()

const emit = defineEmits<{ 'update:expanded': [value: boolean]; resize: [height: number] }>()

/** 이만큼 움직이면 끌기로 본다 */
const DRAG_START_PX = 6
/** 이만큼 끌면 펼치거나 접는다 */
const DRAG_TOGGLE_PX = 48

const sheet = useTemplateRef<HTMLElement>('sheet')
const handle = useTemplateRef<HTMLButtonElement>('handle')
const dragHeight = ref<number | null>(null)
let drag: { pointerId: number; y: number; height: number; moved: boolean } | null = null
let isClickBlocked = false
let observer: ResizeObserver | null = null

const card = computed(() => (expanded ? null : selected))
const availableCount = computed(() => items.filter((item) => item.availableSlotCount > 0).length)
const count = computed(() => `검색 결과 ${items.length}곳`)

// 마우스는 첫 움직임에 손잡이 밖으로 나갈 수 있어, 끄는 동안에는 window에서 듣는다
function stopListening(): void {
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerEnd)
  window.removeEventListener('pointercancel', onPointerEnd)
}

function onPointerDown(event: PointerEvent): void {
  isClickBlocked = false
  if (event.button !== 0 || !sheet.value) return
  drag = {
    pointerId: event.pointerId,
    y: event.clientY,
    height: sheet.value.offsetHeight,
    moved: false,
  }
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerEnd)
  window.addEventListener('pointercancel', onPointerEnd)
}

function onPointerMove(event: PointerEvent): void {
  if (!drag || event.pointerId !== drag.pointerId) return
  const delta = drag.y - event.clientY
  if (!drag.moved && Math.abs(delta) < DRAG_START_PX) return
  drag.moved = true
  // 접힌 시트는 위로, 펼친 시트는 아래로만 따라간다
  dragHeight.value = drag.height + (expanded ? Math.min(delta, 0) : Math.max(delta, 0))
}

function onPointerEnd(event: PointerEvent): void {
  if (!drag || event.pointerId !== drag.pointerId) return
  const delta = drag.y - event.clientY
  isClickBlocked = drag.moved
  drag = null
  dragHeight.value = null
  stopListening()
  if (event.type === 'pointercancel') return
  if (!expanded && delta >= DRAG_TOGGLE_PX) emit('update:expanded', true)
  else if (expanded && delta <= -DRAG_TOGGLE_PX) emit('update:expanded', false)
}

function toggle(event: MouseEvent): void {
  // 끌고 난 뒤의 click은 버린다. 키보드로 누르면 detail이 0이다
  if (isClickBlocked && event.detail !== 0) return
  emit('update:expanded', !expanded)
}

/** [지도 보기]는 누르면 사라지므로 포커스를 손잡이로 옮긴다 */
async function showMap(): Promise<void> {
  emit('update:expanded', false)
  await nextTick()
  handle.value?.focus()
}

onMounted(() => {
  if (!sheet.value) return
  observer = new ResizeObserver(() => {
    if (!expanded && dragHeight.value === null && sheet.value) {
      emit('resize', sheet.value.offsetHeight)
    }
  })
  observer.observe(sheet.value)
})

onBeforeUnmount(() => {
  stopListening()
  observer?.disconnect()
})
</script>

<template>
  <section
    ref="sheet"
    aria-label="검색 결과"
    class="absolute inset-x-0 bottom-0 z-10 flex max-h-[calc(100%_-_var(--fp-space-40))] flex-col overflow-hidden rounded-t-(--fp-radius-xl) border-t border-(--fp-border-default) bg-(--fp-bg-default)"
    :class="{
      'h-[calc(100%_-_var(--fp-space-40))]': expanded,
      'h-[45%]': !expanded && !card && items.length > 1,
    }"
    :style="dragHeight === null ? undefined : { height: `${dragHeight}px` }"
  >
    <div class="shrink-0 touch-none select-none" @pointerdown="onPointerDown">
      <button
        ref="handle"
        type="button"
        class="flex h-[28px] w-full cursor-pointer items-center justify-center focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-(--fp-border-brand)"
        :aria-label="expanded ? '목록 접기' : '목록 펼치기'"
        :aria-expanded="expanded"
        @click="toggle"
      >
        <span class="h-[4px] w-[40px] rounded-(--fp-radius-full) bg-(--fp-border-strong)" />
      </button>
      <div class="flex items-center justify-between gap-(--fp-space-12) px-(--fp-space-20)">
        <!-- 검색어가 길면 검색어만 말줄임한다. 결과 수는 항상 보인다 -->
        <h2 class="type-body-m-strong flex min-w-0 text-(--fp-text-primary)">
          <template v-if="!expanded && label">
            <span class="min-w-0 truncate">{{ label }}</span>
            <span class="shrink-0 whitespace-pre"> · </span>
          </template>
          <span class="shrink-0">{{ count }}</span>
        </h2>
        <p class="type-caption-strong shrink-0 text-(--fp-text-secondary)">
          {{ expanded ? '거리순' : `빈자리 있는 곳 ${availableCount}` }}
        </p>
      </div>
    </div>

    <div
      v-if="card"
      class="flex min-h-0 flex-col gap-(--fp-space-12) overflow-y-auto px-(--fp-space-20) pt-(--fp-space-12) pb-(--fp-space-20)"
    >
      <FacilityCard :item="card" :other-date="otherDate" :to="detailRoute(card)" />
      <AppButton class="w-full" :to="detailRoute(card)">예약 시간 보기</AppButton>
    </div>

    <ul
      v-else
      class="flex min-h-0 flex-1 flex-col gap-(--fp-space-12) overflow-y-auto px-(--fp-space-20) pt-(--fp-space-12)"
      :class="expanded ? 'pb-[88px]' : 'pb-(--fp-space-20)'"
    >
      <li v-for="item in items" :key="item.facilityId">
        <FacilityCard :item="item" :other-date="otherDate" :to="detailRoute(item)" />
      </li>
    </ul>

    <button
      v-if="expanded"
      type="button"
      class="type-body-s-strong absolute bottom-(--fp-space-20) left-1/2 flex h-[44px] -translate-x-1/2 cursor-pointer items-center rounded-(--fp-radius-full) bg-(--fp-feedback-toast) px-(--fp-space-24) whitespace-nowrap text-(--fp-text-inverse) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
      @click="showMap"
    >
      지도 보기
    </button>
  </section>
</template>
