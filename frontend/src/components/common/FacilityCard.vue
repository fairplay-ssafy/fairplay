<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'

import type { FacilitySummary } from '@/api/types'
import { facilityAvailability, type FacilityAvailabilityTone } from '@/constants/statusLabels'
import AppIcon from './AppIcon.vue'

/**
 * 시설 검색 결과 카드 (Figma FacilityCard). 카드 전체가 링크다.
 * Meta는 API에 있는 구·종목만 쓴다 (Design의 동·거리는 없음, 거리는 #34)
 */
const { item, to } = defineProps<{ item: FacilitySummary; to: RouteLocationRaw }>()

const toneClass: Record<FacilityAvailabilityTone, string> = {
  available: 'text-(--fp-status-confirmed-fg)',
  waiting: 'text-(--fp-status-pending-fg)',
  none: 'text-(--fp-text-secondary)',
}

const availability = computed(() => facilityAvailability(item))
const meta = computed(() => [item.areaName, item.sports.join(', ')].filter(Boolean).join(' · '))
</script>

<template>
  <RouterLink
    :to="to"
    class="flex items-center gap-(--fp-space-12) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) py-(--fp-space-12) pr-(--fp-space-16) pl-(--fp-space-12) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
  >
    <!-- 사진 자리. 시설 사진은 상세(#38)에서 보여 준다 -->
    <div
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
