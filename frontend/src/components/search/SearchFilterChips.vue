<script setup lang="ts">
import { computed } from 'vue'

import type { SearchFilters, SearchTimeFilter } from '@/composables/useSearchFilters'
import { formatDateChip } from '@/utils/format'

/** 검색창 아래 필터 칩 줄 (Figma Design SEARCH b·c·d). 상태는 쓰는 쪽(주소 쿼리)이 가진다 */
const { filters, today, dates } = defineProps<{
  filters: SearchFilters
  /** yyyy-MM-dd */
  today: string
  /** 고를 수 있는 날짜 (yyyy-MM-dd) */
  dates: string[]
}>()

const emit = defineEmits<{ change: [patch: Partial<SearchFilters>] }>()

/** 오늘은 `오늘 12/5`, 다른 날짜는 `12/6 (토)` */
function dateLabel(date: string): string {
  const label = formatDateChip(date)
  return date === today ? `오늘 ${label.split(' ')[0]}` : label
}

const selectedDate = computed(() => filters.date ?? today)

function selectDate(event: Event): void {
  if (!(event.target instanceof HTMLSelectElement)) return
  const date = event.target.value
  emit('change', { date: date === today ? null : date })
}

function toggleTime(time: SearchTimeFilter): void {
  emit('change', { time: filters.time === time ? null : time })
}

const toggles = computed(() => [
  {
    label: '빈자리만',
    pressed: filters.available,
    toggle: () => emit('change', { available: !filters.available }),
  },
  { label: '19시 이후', pressed: filters.time === 'evening', toggle: () => toggleTime('evening') },
  {
    label: '6시 이전',
    pressed: filters.time === 'earlyMorning',
    toggle: () => toggleTime('earlyMorning'),
  },
  {
    label: '2km 이내',
    pressed: filters.nearby,
    toggle: () => emit('change', { nearby: !filters.nearby }),
  },
])
</script>

<template>
  <!-- 한 줄 가로 스크롤. 누르는 영역은 44px, 보이는 칩은 36px -->
  <div
    role="group"
    aria-label="검색 필터"
    class="shrink-0 overflow-x-auto bg-(--fp-bg-default) [scrollbar-width:none]"
  >
    <ul class="flex w-max gap-(--fp-space-8) px-(--fp-space-20)">
      <li>
        <!-- 네이티브 select를 칩 위에 투명하게 겹쳐 둔다 -->
        <label class="date-chip relative flex h-[44px] items-center">
          <span
            class="chip type-body-s-strong"
            :class="{ 'chip-selected': filters.date !== null }"
            aria-hidden="true"
          >
            {{ dateLabel(selectedDate) }}
          </span>
          <select
            class="absolute inset-0 w-full cursor-pointer opacity-0"
            aria-label="날짜"
            :value="selectedDate"
            @change="selectDate"
          >
            <option v-for="date in dates" :key="date" :value="date">{{ dateLabel(date) }}</option>
          </select>
        </label>
      </li>
      <li v-for="item in toggles" :key="item.label">
        <button
          type="button"
          :aria-pressed="item.pressed"
          class="chip-target flex h-[44px] cursor-pointer items-center"
          @click="item.toggle"
        >
          <span class="chip type-body-s-strong" :class="{ 'chip-selected': item.pressed }">
            {{ item.label }}
          </span>
        </button>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.chip {
  display: flex;
  align-items: center;
  height: 36px;
  padding-inline: var(--fp-space-16);
  border: 1px solid var(--fp-border-strong);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
  color: var(--fp-text-secondary);
  white-space: nowrap;
}

/* 줄이 overflow-x-auto라 누르는 영역 밖의 포커스 테두리는 잘린다. 보이는 칩 둘레에 그린다 */
.chip-target:focus-visible {
  outline: none;
}

.chip-target:focus-visible .chip,
.date-chip:has(select:focus-visible) .chip {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.chip-selected {
  border-color: var(--fp-brand-primary);
  background: var(--fp-brand-primary);
  color: var(--fp-text-inverse);
}
</style>
