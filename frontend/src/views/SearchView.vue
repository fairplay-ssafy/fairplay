<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'

import { searchFacilities } from '@/api/facility'
import type { FacilityListResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'
import SearchBar from '@/components/search/SearchBar.vue'
import SearchFilterChips from '@/components/search/SearchFilterChips.vue'
import SearchStart from '@/components/search/SearchStart.vue'
import { useGeolocation } from '@/composables/useGeolocation'
import { firstQueryValue, toFilterParams, useSearchFilters } from '@/composables/useSearchFilters'
import { SPORT_CHIPS } from '@/constants/sports'

const route = useRoute()

const q = computed(() => firstQueryValue(route.query.q))
const sport = computed(() => firstQueryValue(route.query.sport))
/** 바로 찾기의 주변·빈자리 링크는 검색어 없이 sort만으로 결과를 연다. 정렬은 거리순 하나라 API에는 보내지 않는다 */
const sort = computed(() => firstQueryValue(route.query.sort))
const hasCondition = computed(() => Boolean(q.value || sport.value || sort.value))
const { filters, today, dates, syncToday, updateFilters } = useSearchFilters()
const { coordinates, requestLocation } = useGeolocation()
/** 위치는 넣지 않는다. 좌표가 늦게 와도 보던 목록을 지우지 않고 다시 조회한다 */
const conditionKey = computed(() =>
  JSON.stringify([q.value, sport.value, sort.value, toFilterParams(filters.value)]),
)

/** 검색창과 빈 결과에 보여 줄 검색 조건. 검색어가 없으면 종목 칩 이름(없으면 원본 값) */
const searchLabel = computed(
  () =>
    q.value ||
    SPORT_CHIPS.find((chip) => chip.sport && chip.sport === sport.value)?.label ||
    sport.value,
)

// 응답이 어느 조건의 것인지 함께 남긴다. 조건이 바뀐 직후에는 이전 결과를 그리지 않는다
const result = shallowRef<{ key: string; response: FacilityListResponse } | null>(null)
const error = shallowRef<{ key: string; message: string } | null>(null)
let latestRequest = 0

async function load(): Promise<void> {
  const request = ++latestRequest
  const key = conditionKey.value
  error.value = null
  try {
    const response = await searchFacilities({
      q: q.value,
      sport: sport.value,
      ...toFilterParams(filters.value),
      ...coordinates.value,
    })
    // 늦게 온 이전 조건의 응답은 버린다
    if (request !== latestRequest) return
    result.value = { key, response }
    syncToday()
  } catch (reason) {
    if (request !== latestRequest) return
    error.value = {
      key,
      message: reason instanceof Error ? reason.message : '잠시 후 다시 시도해 주세요',
    }
  }
}

// 들어올 때와 조건이 바뀔 때만 조회한다 (빈자리 수는 상세에서 다시 확인하므로 주기 조회는 하지 않는다)
watch(
  conditionKey,
  () => {
    if (hasCondition.value) void load()
    else latestRequest += 1
  },
  { immediate: true },
)

// 위치를 기다리지 않고 먼저 조회한다. 검색 조건이 있을 때만 위치 권한을 묻는다
watch(
  hasCondition,
  (value) => {
    if (value) requestLocation()
  },
  { immediate: true },
)
watch(coordinates, () => {
  if (hasCondition.value) void load()
})

const current = computed(() =>
  result.value?.key === conditionKey.value ? result.value.response : null,
)
const currentError = computed(() =>
  !current.value && error.value?.key === conditionKey.value ? error.value.message : null,
)
const isLoading = computed(() => hasCondition.value && !current.value && !currentError.value)
</script>

<template>
  <SearchBar
    :initial-value="searchLabel"
    :autofocus="!hasCondition"
    @resubmit="hasCondition && load()"
  />

  <SearchFilterChips
    v-if="hasCondition"
    :filters="filters"
    :today="today"
    :dates="dates"
    @change="updateFilters"
  />

  <main class="flex flex-1 flex-col bg-(--fp-bg-default)" :aria-busy="isLoading">
    <!-- 검색 조건이 없는 /search는 검색 입력 화면이다 -->
    <SearchStart v-if="!hasCondition" />

    <div v-else-if="currentError" class="flex flex-1 items-center justify-center p-(--fp-space-20)">
      <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
        {{ currentError }}
      </p>
    </div>

    <div
      v-else-if="current && current.count === 0"
      class="flex flex-1 items-center justify-center py-(--fp-space-40)"
    >
      <EmptyState
        icon="search"
        :title="searchLabel ? `'${searchLabel}' 결과가 없어요` : '결과가 없어요'"
        description="조건을 줄이거나 지역을 넓혀 보세요"
      >
        <AppButton
          v-if="filters.available"
          variant="secondary"
          size="medium"
          @click="updateFilters({ available: false })"
        >
          빈자리만 필터 끄기
        </AppButton>
      </EmptyState>
    </div>

    <section v-else-if="current" class="px-(--fp-space-20) pt-(--fp-space-24) pb-(--fp-space-24)">
      <div class="flex items-center justify-between gap-(--fp-space-12)">
        <h2 class="type-body-m-strong text-(--fp-text-primary)">검색 결과 {{ current.count }}곳</h2>
        <p class="type-caption-strong shrink-0 text-(--fp-text-secondary)">거리순</p>
      </div>
      <ul class="mt-(--fp-space-12) flex flex-col gap-(--fp-space-12)">
        <li v-for="item in current.items" :key="item.facilityId">
          <FacilityCard
            :item="item"
            :other-date="filters.date !== null"
            :to="{
              name: 'facility-detail',
              params: { facilityId: item.facilityId },
              query: filters.date ? { date: filters.date } : {},
            }"
          />
        </li>
      </ul>
    </section>
  </main>
</template>
