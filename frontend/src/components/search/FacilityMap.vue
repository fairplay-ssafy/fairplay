<script setup lang="ts">
import { onBeforeUnmount, onMounted, shallowRef, useTemplateRef, watch } from 'vue'

import type { FacilitySummary } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'
import { useGeolocation } from '@/composables/useGeolocation'
import { facilityPinLabel } from '@/constants/statusLabels'
import { loadKakaoMaps, type KakaoMaps } from '@/utils/kakaoMap'

/**
 * 검색 결과 지도 (Figma Design SEARCH b). 핀은 CustomOverlay의 빈 요소에 Teleport로 그린 버튼이다.
 * centerKey: 검색 조건. 바뀐 조건의 첫 결과가 오면 중심을 다시 잡는다 (내 좌표, 없으면 첫 결과)
 * preview: 홈의 보기 전용 미리보기. 확대·축소·현재 위치 버튼을 그리지 않는다
 */
const { items, selectedId, centerKey, preview } = defineProps<{
  items: FacilitySummary[]
  selectedId: number | null
  centerKey: string
  preview?: boolean
}>()

const emit = defineEmits<{ select: [facilityId: number]; unavailable: [] }>()

/** 고정 확대 수준 */
const INITIAL_LEVEL = 6
const SELECTED_Z_INDEX = 10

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
    pin.overlay.setZIndex(pin.item.facilityId === selectedId ? SELECTED_Z_INDEX : 1)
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
  center()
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
watch(() => selectedId, syncSelection)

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
        :aria-label="`${pin.item.name}, ${facilityPinLabel(pin.item).label}`"
        :aria-pressed="pin.item.facilityId === selectedId"
        @click="emit('select', pin.item.facilityId)"
      >
        <span
          class="pin-label type-caption-strong"
          :class="
            pin.item.facilityId === selectedId
              ? 'pin-selected'
              : `pin-${facilityPinLabel(pin.item).tone}`
          "
        >
          {{ facilityPinLabel(pin.item).label }}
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
  border-color: var(--fp-brand-primary);
  background: var(--fp-brand-primary);
  color: var(--fp-text-inverse);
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
