<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import { useRoute, type LocationQueryValue } from 'vue-router'

import { searchFacilities } from '@/api/facility'
import type { FacilityListResponse } from '@/api/types'
import EmptyState from '@/components/common/EmptyState.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'
import SearchBar from '@/components/search/SearchBar.vue'
import { SPORT_CHIPS } from '@/constants/sports'

const route = useRoute()

/** 쿼리 값 하나를 꺼낸다. 같은 이름이 여러 번 오면 첫 값, 앞뒤 공백은 지운다 */
function firstQueryValue(value: LocationQueryValue | LocationQueryValue[] | undefined): string {
  const first = Array.isArray(value) ? value[0] : value
  return first?.trim() ?? ''
}

const q = computed(() => firstQueryValue(route.query.q))
const sport = computed(() => firstQueryValue(route.query.sport))
const hasCondition = computed(() => Boolean(q.value || sport.value))
const conditionKey = computed(() => JSON.stringify([q.value, sport.value]))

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
    const response = await searchFacilities({ q: q.value, sport: sport.value })
    // 늦게 온 이전 조건의 응답은 버린다
    if (request !== latestRequest) return
    result.value = { key, response }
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

  <main class="flex flex-1 flex-col bg-(--fp-bg-default)" :aria-busy="isLoading">
    <!-- 쿼리 없는 /search는 검색 입력 화면이다. 최근 검색·바로 찾기는 #40 -->
    <template v-if="!hasCondition" />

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
        :title="`'${searchLabel}' 결과가 없어요`"
        description="조건을 줄이거나 지역을 넓혀 보세요"
      />
    </div>

    <section v-else-if="current" class="px-(--fp-space-20) pt-(--fp-space-24) pb-(--fp-space-24)">
      <h2 class="type-body-m-strong text-(--fp-text-primary)">검색 결과 {{ current.count }}곳</h2>
      <ul class="mt-(--fp-space-12) flex flex-col gap-(--fp-space-12)">
        <li v-for="item in current.items" :key="item.facilityId">
          <FacilityCard
            :item="item"
            :to="{ name: 'facility-detail', params: { facilityId: item.facilityId } }"
          />
        </li>
      </ul>
    </section>
  </main>
</template>
