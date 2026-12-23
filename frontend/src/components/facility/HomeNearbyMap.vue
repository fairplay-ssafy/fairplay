<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { RouterLink } from 'vue-router'

import { searchFacilities } from '@/api/facility'
import type { FacilitySummary } from '@/api/types'
import FacilityMap from '@/components/search/FacilityMap.vue'
import { useGeolocation } from '@/composables/useGeolocation'
import { hasKakaoMapKey } from '@/utils/kakaoMap'

/**
 * 홈 "내 주변 시설" 지도 미리보기. 가까운 시설의 핀만 보여 주고 조작은 검색 지도 화면에서 한다.
 * 들어올 때와 내 좌표가 도착할 때만 조회한다. 보여 줄 지도가 없으면 영역 전체를 숨긴다 (홈의 부가 영역, adr/62)
 */
const PREVIEW_COUNT = 10

const { coordinates, requestLocation } = useGeolocation()

const items = shallowRef<FacilitySummary[] | null>(null)
const preview = computed(() => items.value?.slice(0, PREVIEW_COUNT) ?? [])
const isMapUnavailable = ref(false)

let latestRequest = 0

async function load(): Promise<void> {
  const request = ++latestRequest
  try {
    const response = await searchFacilities({ ...coordinates.value })
    // 늦게 온 이전 좌표의 응답은 버린다
    if (request === latestRequest) items.value = response.items
  } catch {
    // 오류 문구로 홈을 밀어내지 않는다. 앞서 받은 결과가 있으면 그대로 둔다
  }
}

// 지도를 그릴 수 없으면 조회하지 않고 위치 권한도 묻지 않는다
if (hasKakaoMapKey()) {
  // 위치를 기다리지 않고 먼저 조회한다
  watch(coordinates, () => void load(), { immediate: true })
  requestLocation()
}

onBeforeUnmount(() => {
  latestRequest += 1
})
</script>

<template>
  <section
    v-if="preview.length > 0 && !isMapUnavailable"
    class="mt-(--fp-space-20)"
    aria-labelledby="home-nearby"
  >
    <div
      class="flex min-h-[44px] items-center justify-between gap-(--fp-space-12) px-(--fp-space-20)"
    >
      <h2 id="home-nearby" class="type-body-m-strong text-(--fp-text-primary)">내 주변 시설</h2>
      <RouterLink
        :to="{ name: 'search', query: { sort: 'distance' } }"
        class="type-caption-strong flex min-h-[44px] shrink-0 items-center rounded-(--fp-radius-sm) text-(--fp-text-brand) focus-visible:outline-2 focus-visible:outline-(--fp-border-brand)"
      >
        지도로 크게 보기 <span aria-hidden="true">&nbsp;›</span>
      </RouterLink>
    </div>

    <!-- 보기 전용. inert라 끌거나 눌러도 지도가 받지 않아 그 위에서 페이지가 스크롤된다 -->
    <div class="mx-(--fp-space-20) mt-(--fp-space-8)">
      <div class="h-[160px] overflow-hidden rounded-(--fp-radius-md)" inert>
        <FacilityMap
          preview
          :items="preview"
          :selected-id="null"
          center-key="home-preview"
          @unavailable="isMapUnavailable = true"
        />
      </div>
    </div>
  </section>
</template>
