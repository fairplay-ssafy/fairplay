<script setup lang="ts">
import { computed } from 'vue'

import BottomSheet from '@/components/common/BottomSheet.vue'
import { formatDateChip } from '@/utils/format'

/** 검색 날짜 선택 시트. 날짜를 누르면 select를 올리고 닫는다 */
const { today, dates, selected } = defineProps<{
  /** yyyy-MM-dd */
  today: string
  /** 고를 수 있는 날짜 (yyyy-MM-dd), 오늘부터 차례로 */
  dates: string[]
  selected: string
}>()
const open = defineModel<boolean>('open', { required: true })
const emit = defineEmits<{ select: [date: string] }>()

const tiles = computed(() =>
  dates.map((date, index) => {
    // `12/6 (일)` → 일 6, 요일 일
    const label = formatDateChip(date)
    const [monthDay = '', weekday = ''] = label.split(' ')
    const day = monthDay.split('/')[1] ?? ''
    const relative = date === today ? '오늘' : index === 1 ? '내일' : ''
    return {
      date,
      day,
      caption: relative || weekday.replace(/[()]/g, ''),
      name: [relative, label].filter(Boolean).join(' '),
      sunday: weekday === '(일)',
    }
  }),
)

function pick(date: string): void {
  emit('select', date)
  open.value = false
}
</script>

<template>
  <BottomSheet v-model:open="open" title="날짜 선택">
    <ul class="grid grid-cols-4 gap-(--fp-space-8)">
      <li v-for="tile in tiles" :key="tile.date">
        <button
          type="button"
          :aria-pressed="tile.date === selected"
          :aria-label="tile.name"
          class="mx-auto flex aspect-square w-full max-w-[68px] cursor-pointer flex-col items-center justify-center rounded-(--fp-radius-full) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
          :class="
            tile.date === selected
              ? 'bg-(--fp-brand-primary) text-(--fp-text-inverse)'
              : [
                  'bg-(--fp-bg-muted)',
                  tile.sunday ? 'text-(--fp-text-danger)' : 'text-(--fp-text-primary)',
                ]
          "
          @click="pick(tile.date)"
        >
          <span class="type-caption">{{ tile.caption }}</span>
          <span class="type-title-s">{{ tile.day }}</span>
        </button>
      </li>
    </ul>
  </BottomSheet>
</template>
