<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { searchFacilities } from '@/api/facility'
import type { FacilityListResponse, FacilitySummary } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'
import FacilityMap from '@/components/search/FacilityMap.vue'
import ResultSheet from '@/components/search/ResultSheet.vue'
import SearchBar from '@/components/search/SearchBar.vue'
import SearchFilterChips from '@/components/search/SearchFilterChips.vue'
import SearchStart from '@/components/search/SearchStart.vue'
import { useGeolocation } from '@/composables/useGeolocation'
import { firstQueryValue, toFilterParams, useSearchFilters } from '@/composables/useSearchFilters'
import { findFocusDistrict } from '@/constants/seoulDistricts'
import { SPORT_CHIPS } from '@/constants/sports'
import { hasKakaoMapKey } from '@/utils/kakaoMap'

const route = useRoute()
const router = useRouter()

const q = computed(() => firstQueryValue(route.query.q))
const sport = computed(() => firstQueryValue(route.query.sport))
/** 주변·빈자리 바로 찾기 링크는 검색어 없이 sort로 결과를 연다. 정렬은 거리순 하나라 API에는 보내지 않는다 */
const sort = computed(() => firstQueryValue(route.query.sort))
/** 내 즐겨찾기만 보기. 로그인하지 않았으면 서버가 401을 주고 로그인 화면으로 이동한다 */
const favorite = computed(() => firstQueryValue(route.query.favorite) === 'true')
const hasCondition = computed(() => Boolean(q.value || sport.value || sort.value || favorite.value))
const { filters, today, dates, syncToday, updateFilters } = useSearchFilters()
const { coordinates, requestLocation } = useGeolocation()
/** 위치는 넣지 않는다. 좌표가 늦게 와도 보던 목록을 지우지 않고 다시 조회한다 */
const conditionKey = computed(() =>
  JSON.stringify([q.value, sport.value, sort.value, favorite.value, toFilterParams(filters.value)]),
)

/** 검색어에서 서울 자치구 한 곳을 찾으면 지도를 그 구 전체에 맞춘다. 조회 좌표(lat·lng)는 계속 실제 내 위치다 */
const focusDistrict = computed(() => findFocusDistrict(q.value))

/**
 * 같은 검색어를 다시 제출한 횟수. 주소가 바뀌지 않아 conditionKey가 그대로이므로(응답 매칭에 쓴다)
 * 지도 중심 키에만 더해 다시 포커스한다
 */
const submitCount = ref(0)
const mapCenterKey = computed(() => `${conditionKey.value}#${submitCount.value}`)

function resubmit(): void {
  if (!hasCondition.value) return
  submitCount.value += 1
  void load()
}

/** 검색창과 빈 결과에 보여 줄 검색 조건. 검색어가 없으면 종목 칩 이름(없으면 원본 값) */
const searchLabel = computed(
  () =>
    q.value ||
    SPORT_CHIPS.find((chip) => chip.sport && chip.sport === sport.value)?.label ||
    sport.value,
)

/** 목록을 좁히는 조건 없이 즐겨찾기만 볼 때. 이때 0건이면 즐겨찾기가 하나도 없는 것이다 */
const isAllFavorites = computed(
  () =>
    favorite.value && !q.value && !sport.value && !filters.value.available && !filters.value.nearby,
)

const emptyTitle = computed(() => {
  // 즐겨찾기 이름은 검색창에 넣지 않는다. 그대로 제출하면 검색어가 되기 때문이다
  const label = searchLabel.value || (favorite.value ? '즐겨찾기' : '')
  return label ? `'${label}' 결과가 없어요` : '결과가 없어요'
})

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
      favorite: favorite.value,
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

/** 키가 없거나 SDK를 불러오지 못하면 지도 없이 목록 화면을 쓴다. 화면에 다시 들어오면 다시 시도한다 */
const isMapUnavailable = ref(!hasKakaoMapKey())
/** 조회 중에도 지도는 남겨 두고 핀과 시트만 비운다. 빈 결과와 오류는 목록 화면과 같이 보여 준다 */
const showsMap = computed(
  () =>
    hasCondition.value &&
    !isMapUnavailable.value &&
    !currentError.value &&
    current.value?.count !== 0,
)

/** 지도 화면에서 시트를 펼친 상태 (주소의 view=list) */
const isExpanded = computed(() => firstQueryValue(route.query.view) === 'list')

function setExpanded(value: boolean): void {
  const query = { ...route.query }
  if (value) query.view = 'list'
  else delete query.view
  void router.replace({ query })
}

const selectedId = ref<number | null>(null)
const selected = computed(
  () => current.value?.items.find((item) => item.facilityId === selectedId.value) ?? null,
)
// 새 결과에 없는 시설은 선택을 푼다
watch(current, (value) => {
  if (value && !selected.value) selectedId.value = null
})

/** 같은 핀을 다시 누르면 선택을 풀어 목록을 보여 준다 */
function toggleSelected(facilityId: number): void {
  selectedId.value = selectedId.value === facilityId ? null : facilityId
}

/** 접힌 시트의 높이. 지도는 그 위까지만 그려 핀과 지도 로고가 가려지지 않게 한다 */
const sheetHeight = ref(0)

function detailRoute(item: FacilitySummary) {
  return {
    name: 'facility-detail',
    params: { facilityId: item.facilityId },
    query: filters.value.date ? { date: filters.value.date } : {},
  }
}
</script>

<template>
  <SearchBar :initial-value="searchLabel" :autofocus="!hasCondition" @resubmit="resubmit" />

  <SearchFilterChips
    v-if="hasCondition"
    :filters="filters"
    :today="today"
    :dates="dates"
    @change="updateFilters"
  />

  <main
    v-if="showsMap"
    class="relative min-h-[360px] flex-1 overflow-hidden bg-(--fp-bg-muted)"
    :aria-busy="isLoading"
  >
    <!-- 펼친 시트 뒤의 지도는 조작하지 않는다 -->
    <div
      class="absolute inset-x-0 top-0"
      :style="{ bottom: `${sheetHeight}px` }"
      :inert="isExpanded && current !== null"
    >
      <FacilityMap
        :items="current?.items ?? []"
        :selected-id="selectedId"
        :center-key="mapCenterKey"
        :focus-bounds="focusDistrict?.bounds ?? null"
        @select="toggleSelected"
        @unavailable="isMapUnavailable = true"
      />
    </div>
    <ResultSheet
      v-if="current"
      :items="current.items"
      :selected="selected"
      :expanded="isExpanded"
      :label="searchLabel"
      :other-date="filters.date !== null"
      :detail-route="detailRoute"
      @update:expanded="setExpanded"
      @resize="sheetHeight = $event"
    />
  </main>

  <main v-else class="flex flex-1 flex-col bg-(--fp-bg-default)" :aria-busy="isLoading">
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
        v-if="isAllFavorites"
        icon="star"
        title="즐겨찾는 시설이 없어요"
        description="시설 화면에서 ☆를 누르면 여기에 모여요"
      />
      <EmptyState
        v-else
        icon="search"
        :title="emptyTitle"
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
          <FacilityCard :item="item" :other-date="filters.date !== null" :to="detailRoute(item)" />
        </li>
      </ul>
    </section>
  </main>
</template>
