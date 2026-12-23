<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowRef, useTemplateRef, watch } from 'vue'

import type { FacilitySummary } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'
import { useGeolocation } from '@/composables/useGeolocation'
import { facilityPinLabel } from '@/constants/statusLabels'
import { loadKakaoMaps, type KakaoMaps } from '@/utils/kakaoMap'

/**
 * 검색 결과 지도 (Figma Design SEARCH b). 핀은 CustomOverlay의 빈 요소에 Teleport로 그린 버튼이다.
 * centerKey: 검색 조건. 바뀐 조건의 첫 결과가 오면 중심을 다시 잡는다 (내 좌표, 없으면 첫 결과)
 * preview: 홈의 보기 전용 미리보기. 확대·축소·현재 위치 버튼을 그리지 않고,
 * 사용자가 움직일 수 없으므로 내 위치와 가까운 시설이 보이게 범위를 맞춘다 (items는 거리순)
 */
const { items, selectedId, centerKey, preview } = defineProps<{
  items: FacilitySummary[]
  selectedId: number | null
  centerKey: string
  preview?: boolean
}>()

const emit = defineEmits<{ select: [facilityId: number]; unavailable: [] }>()

/** 조회 중이거나 결과에서 사라진 선택으로 다른 핀까지 흐려지지 않게 한다 */
const activeSelectedId = computed(() =>
  !preview && items.some((item) => item.facilityId === selectedId) ? selectedId : null,
)

/** 고정 확대 수준 */
const INITIAL_LEVEL = 6
const SELECTED_Z_INDEX = 10
/** 미리보기 범위에 반드시 넣는 가까운 시설 수. 다 넣으면 낮은 지도에서 핀이 겹친다 */
const PREVIEW_FIT_COUNT = 3
/** 시설이 모여 있어도 이보다 크게 확대하지 않는다 */
const PREVIEW_MIN_LEVEL = 4
/** 핀 중심에서 가장자리까지 두는 여백(px). 핀 라벨과 아래쪽 지도 로고를 고려한다 */
const PREVIEW_PADDING = { top: 24, side: 48, bottom: 32 }

interface Pin {
  item: FacilitySummary
  element: HTMLElement
  overlay: kakao.maps.CustomOverlay
}

const { coordinates, requestLocation } = useGeolocation()
const container = useTemplateRef<HTMLDivElement>('container')
const pins = shallowRef<Pin[]>([])
const me = shallowRef<{ element: HTMLElement; overlay: kakao.maps.CustomOverlay } | null>(null)
const isReady = shallowRef(false)

let maps: KakaoMaps | null = null
let map: kakao.maps.Map | null = null
let observer: ResizeObserver | null = null
let isDisposed = false
let centeredKey: string | null = null
let isCenteredOnMe = false
/** 사용자가 지도를 끌었으면 늦게 온 내 위치로 옮기지 않는다 */
let isMovedByUser = false
/** 현재 위치 버튼을 눌렀는데 좌표가 아직 없다 */
let isWaitingForMe = false

function onDragStart(): void {
  isMovedByUser = true
}

function toLatLng(position: { lat: number; lng: number }): kakao.maps.LatLng {
  if (!maps) throw new Error('지도가 준비되지 않았어요')
  return new maps.LatLng(position.lat, position.lng)
}

function center(): void {
  const first = items[0]
  if (!maps || !container.value) return
  const mine = coordinates.value
  const target = mine ?? first

  if (first && target && centeredKey !== centerKey) {
    if (map) {
      map.setCenter(toLatLng(target))
    } else {
      map = new maps.Map(container.value, { center: toLatLng(target), level: INITIAL_LEVEL })
      maps.event.addListener(map, 'dragstart', onDragStart)
      isReady.value = true
    }
    centeredKey = centerKey
    isCenteredOnMe = Boolean(mine)
    isMovedByUser = false
  } else if (map && mine && (isWaitingForMe || (!isCenteredOnMe && !isMovedByUser))) {
    map.panTo(toLatLng(mine))
    isCenteredOnMe = true
  }
  if (mine) isWaitingForMe = false
}

function fitPreview(): void {
  if (!maps || !map || items.length === 0) return
  const bounds = new maps.LatLngBounds()
  for (const item of items.slice(0, PREVIEW_FIT_COUNT)) bounds.extend(toLatLng(item))
  if (coordinates.value) bounds.extend(toLatLng(coordinates.value))
  const { top, side, bottom } = PREVIEW_PADDING
  map.setBounds(bounds, top, side, bottom, side)
  if (map.getLevel() < PREVIEW_MIN_LEVEL) map.setLevel(PREVIEW_MIN_LEVEL)
}

function syncPins(): void {
  if (!maps || !map) return
  const previous = new Map(pins.value.map((pin) => [pin.item.facilityId, pin]))
  pins.value = items.map((item) => {
    const existing = previous.get(item.facilityId)
    previous.delete(item.facilityId)
    if (existing) {
      existing.overlay.setPosition(toLatLng(item))
      return { ...existing, item }
    }
    const element = document.createElement('div')
    const overlay = new maps!.CustomOverlay({
      position: toLatLng(item),
      content: element,
      xAnchor: 0.5,
      yAnchor: 0.5,
      clickable: true,
    })
    overlay.setMap(map)
    return { item, element, overlay }
  })
  for (const pin of previous.values()) pin.overlay.setMap(null)
  syncSelection()
}

function syncSelection(): void {
  for (const pin of pins.value) {
    pin.overlay.setZIndex(pin.item.facilityId === activeSelectedId.value ? SELECTED_Z_INDEX : 1)
  }
}

function syncMe(): void {
  const mine = coordinates.value
  if (!maps || !map || !mine) return
  if (me.value) {
    me.value.overlay.setPosition(toLatLng(mine))
    return
  }
  const element = document.createElement('div')
  const overlay = new maps.CustomOverlay({ position: toLatLng(mine), content: element })
  overlay.setMap(map)
  me.value = { element, overlay }
}

function render(): void {
  // 미리보기의 center()는 지도를 만들 때만 쓴다. 이후의 panTo는 맞춘 범위를 덮어쓴다
  if (!preview || !map) center()
  if (preview) fitPreview()
  syncPins()
  syncMe()
}

function zoom(step: number): void {
  map?.setLevel(map.getLevel() + step)
}

function moveToMe(): void {
  if (coordinates.value) {
    map?.panTo(toLatLng(coordinates.value))
    return
  }
  isWaitingForMe = true
  requestLocation()
}

watch([() => items, () => centerKey, coordinates], render)
watch(activeSelectedId, syncSelection)

onMounted(async () => {
  const loaded = await loadKakaoMaps()
  if (isDisposed) return
  if (!loaded) {
    emit('unavailable')
    return
  }
  maps = loaded
  render()
  if (!container.value) return
  observer = new ResizeObserver(() => {
    if (!map) return
    if (preview) {
      map.relayout()
      fitPreview()
      return
    }
    const position = map.getCenter()
    map.relayout()
    map.setCenter(position)
  })
  observer.observe(container.value)
})

onBeforeUnmount(() => {
  isDisposed = true
  observer?.disconnect()
  if (map) maps?.event.removeListener(map, 'dragstart', onDragStart)
  for (const pin of pins.value) pin.overlay.setMap(null)
  me.value?.overlay.setMap(null)
  map = null
})
</script>

<template>
  <div class="relative isolate h-full w-full bg-(--fp-bg-muted)">
    <div ref="container" class="h-full w-full" role="region" aria-label="시설 지도" />

    <Teleport v-for="pin in pins" :key="pin.item.facilityId" :to="pin.element">
      <button
        type="button"
        class="pin"
        :class="{
          'pin-dimmed': activeSelectedId !== null && pin.item.facilityId !== activeSelectedId,
        }"
        :aria-label="`${pin.item.name}, ${facilityPinLabel(pin.item).label}`"
        :aria-pressed="pin.item.facilityId === activeSelectedId"
        @click="emit('select', pin.item.facilityId)"
      >
        <span
          class="pin-label type-caption-strong"
          :class="
            pin.item.facilityId === activeSelectedId
              ? 'pin-selected'
              : `pin-${facilityPinLabel(pin.item).tone}`
          "
        >
          {{ facilityPinLabel(pin.item).label }}
          <span
            v-if="pin.item.facilityId === activeSelectedId"
            class="pin-check"
            aria-hidden="true"
          >
            <AppIcon name="check" :size="12" />
          </span>
        </span>
      </button>
    </Teleport>

    <Teleport v-if="me" :to="me.element">
      <span class="me-dot" role="img" aria-label="내 위치" />
    </Teleport>

    <div
      v-if="isReady && !preview"
      class="absolute right-(--fp-space-12) bottom-(--fp-space-32) z-10 flex flex-col gap-(--fp-space-8)"
    >
      <button type="button" class="map-control" aria-label="지도 확대" @click="zoom(-1)">
        <AppIcon name="plus" :size="20" />
      </button>
      <button type="button" class="map-control" aria-label="지도 축소" @click="zoom(1)">
        <AppIcon name="minus" :size="20" />
      </button>
      <button type="button" class="map-control" aria-label="현재 위치로" @click="moveToMe">
        <AppIcon name="locate" :size="20" />
      </button>
    </div>
  </div>
</template>

<style scoped>
/* 누르는 영역은 44px, 보이는 핀은 32px */
.pin {
  display: flex;
  align-items: center;
  min-width: 44px;
  height: 44px;
  cursor: pointer;
}

.pin:focus-visible {
  outline: none;
}

.pin:focus-visible .pin-label {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.pin-label {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 32px;
  padding-inline: var(--fp-space-12);
  border: 2px solid;
  border-radius: var(--fp-radius-full);
  white-space: nowrap;
}

.pin-available {
  border-color: var(--fp-status-confirmed-fg);
  background: var(--fp-status-confirmed-fg);
  color: var(--fp-text-inverse);
}

.pin-waiting {
  border-color: var(--fp-status-pending-fg);
  background: var(--fp-bg-default);
  color: var(--fp-status-pending-fg);
}

.pin-selected {
  padding-inline-end: var(--fp-space-24);
  border-color: var(--fp-brand-primary);
  background: var(--fp-brand-primary);
  color: var(--fp-text-inverse);
}

/* 배경과 테두리를 약하게 하되 글자는 읽을 수 있도록 어두운 토큰을 쓴다 */
.pin-dimmed .pin-label {
  border-color: var(--fp-border-strong);
  background: var(--fp-bg-default);
  color: var(--fp-text-primary);
  opacity: 0.72;
}

.pin-dimmed:focus-visible .pin-label {
  opacity: 1;
}

.pin-check {
  position: absolute;
  top: calc(-1 * var(--fp-space-8));
  right: calc(-1 * var(--fp-space-4));
  display: flex;
  align-items: center;
  justify-content: center;
  width: var(--fp-space-20);
  height: var(--fp-space-20);
  border: 2px solid var(--fp-bg-default);
  border-radius: var(--fp-radius-full);
  background: var(--fp-brand-primary);
  color: var(--fp-text-inverse);
  pointer-events: none;
}

.me-dot {
  display: block;
  width: 16px;
  height: 16px;
  border: 3px solid var(--fp-bg-default);
  border-radius: var(--fp-radius-full);
  background: var(--fp-brand-primary);
}

.map-control {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border: 1px solid var(--fp-border-default);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
  color: var(--fp-text-primary);
  cursor: pointer;
}

.map-control:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
