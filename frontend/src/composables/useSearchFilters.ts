import { computed, ref, watch } from 'vue'
import { useRoute, useRouter, type LocationQuery, type LocationQueryValue } from 'vue-router'

import { getServerTimeOffsetMs } from '@/api/client'
import type { FacilitySearchParams } from '@/api/types'
import { addDays, toSeoulDate } from '@/utils/format'

/** 시간대 칩은 하나만 켠다. evening: 19시 이후, earlyMorning: 6시 이전 */
export type SearchTimeFilter = 'evening' | 'earlyMorning'

export interface SearchFilters {
  /** yyyy-MM-dd. null이면 오늘 */
  date: string | null
  available: boolean
  time: SearchTimeFilter | null
  /** 2km 이내 */
  nearby: boolean
}

/** 날짜 칩은 오늘 ~ +7일 */
const DATE_OPTION_COUNT = 8
const EVENING_FROM = '19:00'
const EARLY_MORNING_TO = '06:00'
const NEARBY_RADIUS_KM = 2
/** 이 화면이 주소에 쓰는 필터 이름. API 파라미터 이름 그대로다 (adr/36) */
const FILTER_KEYS = ['date', 'available', 'timeFrom', 'timeTo', 'radiusKm'] as const

/** 쿼리 값 하나를 꺼낸다. 같은 이름이 여러 번 오면 첫 값, 앞뒤 공백은 지운다 */
export function firstQueryValue(
  value: LocationQueryValue | LocationQueryValue[] | undefined,
): string {
  const first = Array.isArray(value) ? value[0] : value
  return first?.trim() ?? ''
}

function currentSeoulDate(): string {
  return toSeoulDate(Date.now() + getServerTimeOffsetMs())
}

/** 필터를 API 파라미터(=주소 쿼리) 값으로 바꾼다. 꺼진 필터는 넣지 않는다 */
export function toFilterParams(filters: SearchFilters): FacilitySearchParams {
  const params: FacilitySearchParams = {}
  if (filters.date) params.date = filters.date
  if (filters.available) params.available = true
  if (filters.time === 'evening') params.timeFrom = EVENING_FROM
  if (filters.time === 'earlyMorning') params.timeTo = EARLY_MORNING_TO
  if (filters.nearby) params.radiusKm = NEARBY_RADIUS_KM
  return params
}

function withFilters(query: LocationQuery, filters: SearchFilters): LocationQuery {
  const next = { ...query }
  for (const key of FILTER_KEYS) delete next[key]
  for (const [key, value] of Object.entries(toFilterParams(filters))) next[key] = String(value)
  return next
}

/**
 * 검색 필터와 주소 쿼리를 맞춘다. 칩으로 만들 수 없는 값(형식 오류, 오늘 ~ +7일 밖의 날짜 등)은 버린다.
 * 오늘은 기기 시계 대신 X-Server-Time 보정값으로 구하므로, 검색 응답을 받을 때마다 syncToday를 부른다.
 * 주소 정리는 첫 응답 뒤에만 한다 (그 전에 지우면 기기 시계가 틀릴 때 올바른 날짜를 잃는다)
 */
export function useSearchFilters() {
  const route = useRoute()
  const router = useRouter()

  const today = ref(currentSeoulDate())
  const isTodaySynced = ref(false)
  const dates = computed(() =>
    Array.from({ length: DATE_OPTION_COUNT }, (_, index) => addDays(today.value, index)),
  )

  const filters = computed<SearchFilters>(() => {
    const date = firstQueryValue(route.query.date)
    let time: SearchTimeFilter | null = null
    if (firstQueryValue(route.query.timeFrom) === EVENING_FROM) time = 'evening'
    else if (firstQueryValue(route.query.timeTo) === EARLY_MORNING_TO) time = 'earlyMorning'
    return {
      date: date !== today.value && dates.value.includes(date) ? date : null,
      available: firstQueryValue(route.query.available) === 'true',
      time,
      nearby: firstQueryValue(route.query.radiusKm) === String(NEARBY_RADIUS_KM),
    }
  })

  function syncToday(): void {
    today.value = currentSeoulDate()
    isTodaySynced.value = true
  }

  function updateFilters(patch: Partial<SearchFilters>): void {
    void router.replace({ query: withFilters(route.query, { ...filters.value, ...patch }) })
  }

  watch([() => route.query, today, isTodaySynced], () => {
    if (route.name !== 'search' || !isTodaySynced.value) return
    const next = withFilters(route.query, filters.value)
    const isSame = FILTER_KEYS.every((key) => route.query[key] === next[key])
    if (!isSame) void router.replace({ query: next })
  })

  return { filters, today, dates, syncToday, updateFilters }
}
