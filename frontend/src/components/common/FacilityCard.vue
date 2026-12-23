<script setup lang="ts">
import { computed, ref } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'

import type { FacilitySummary } from '@/api/types'
import { facilityAvailability, type FacilityAvailabilityTone } from '@/constants/statusLabels'
import { formatDistance } from '@/utils/format'
import AppIcon from './AppIcon.vue'

/**
 * 시설 검색 결과 카드 (Figma FacilityCard). 카드 전체가 링크다.
 * Meta는 구·종목·거리다 (Design의 동은 API에 없어 구를 쓴다). otherDate: 오늘이 아닌 날짜의 요약.
 * hideDistance: 위치를 보내지 않는 조회(홈 즐겨찾기)는 거리가 기본 좌표 기준이라 뺀다
 */
const { item, to, otherDate, hideDistance } = defineProps<{
  item: FacilitySummary
  to: RouteLocationRaw
  otherDate?: boolean
  hideDistance?: boolean
}>()

const toneClass: Record<FacilityAvailabilityTone, string> = {
  available: 'text-(--fp-status-confirmed-fg)',
  waiting: 'text-(--fp-status-pending-fg)',
  none: 'text-(--fp-text-secondary)',
}

// 핀 선택 카드는 인스턴스가 재사용되므로, 실패 여부가 아니라 실패한 URL을 기억한다
const brokenImageUrl = ref<string | null>(null)

const availability = computed(() => facilityAvailability(item, otherDate))
const meta = computed(() =>
  [item.areaName, item.sports.join(', '), hideDistance ? '' : formatDistance(item.distanceKm)]
    .filter(Boolean)
    .join(' · '),
)
</script>

<template>
  <RouterLink
    :to="to"
    class="flex items-center gap-(--fp-space-12) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) py-(--fp-space-12) pr-(--fp-space-16) pl-(--fp-space-12) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
  >
    <!-- :key로 img를 새로 만들어, 핀을 바꿨을 때 이전 시설 사진이 남지 않게 한다 -->
    <img
      v-if="item.imageUrl && item.imageUrl !== brokenImageUrl"
      :key="item.imageUrl"
      :src="item.imageUrl"
      alt=""
      loading="lazy"
      class="size-[64px] shrink-0 rounded-(--fp-radius-md) bg-(--fp-bg-muted) object-cover"
      @error="brokenImageUrl = ($event.target as HTMLImageElement).getAttribute('src')"
    />
    <div
      v-else
      class="size-[64px] shrink-0 rounded-(--fp-radius-md) bg-(--fp-bg-muted)"
      aria-hidden="true"
    />
    <div class="min-w-0 flex-1">
      <h3 class="type-body-l-strong wrap-anywhere break-keep text-(--fp-text-primary)">
        {{ item.name }}
      </h3>
      <p class="type-caption mt-(--fp-space-4) wrap-anywhere text-(--fp-text-secondary)">
        {{ meta }}
      </p>
      <p class="type-caption-strong mt-(--fp-space-4)" :class="toneClass[availability.tone]">
        {{ availability.label }}
      </p>
    </div>
    <AppIcon class="text-(--fp-text-secondary)" name="chevron-right" :size="18" />
  </RouterLink>
</template>
