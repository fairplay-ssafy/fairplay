<script setup lang="ts">
import { computed } from 'vue'

import type { FacilityDetailResponse } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'
import { sportArtOf } from '@/components/common/sportArt'

/** 질문하기 전 첫 화면. 어느 시설 이야기인지와 물어볼 수 있는 것을 보여 준다 */
const { facility, examples } = defineProps<{
  facility: FacilityDetailResponse
  examples: readonly string[]
}>()
const emit = defineEmits<{ ask: [question: string] }>()

const art = computed(() => sportArtOf(facility.spaces.map((space) => space.sport)))
</script>

<template>
  <section class="flex flex-1 flex-col items-center text-center">
    <p
      class="type-title-s flex max-w-full items-center gap-(--fp-space-8) rounded-(--fp-radius-full) bg-(--fp-brand-subtle) px-(--fp-space-20) py-(--fp-space-12) text-(--fp-brand-on-subtle)"
    >
      <AppIcon class="shrink-0" name="map-pin" :size="28" />
      <span class="min-w-0 wrap-anywhere break-keep">{{ facility.name }}</span>
    </p>

    <div class="flex flex-1 flex-col items-center justify-center py-(--fp-space-16)">
      <div class="relative px-(--fp-space-24)">
        <img :src="art" alt="" class="art object-contain" />
        <AppIcon
          class="absolute top-0 right-0 text-(--fp-brand-primary)"
          name="sparkles"
          :size="24"
        />
      </div>
      <h2 class="type-title-m mt-(--fp-space-16) break-keep text-(--fp-text-primary)">
        이 시설,<br />궁금한 걸 물어보세요
      </h2>
      <p class="type-body-s mt-(--fp-space-8) break-keep text-(--fp-text-secondary)">
        시설 안내문을 근거로 답하고<br />원문도 함께 보여 드려요
      </p>
    </div>

    <ul aria-label="자주 묻는 질문" class="flex w-full flex-col gap-(--fp-space-8)">
      <li v-for="example in examples" :key="example">
        <button
          type="button"
          class="example type-body-m flex min-h-[52px] w-full cursor-pointer items-center justify-between gap-(--fp-space-8) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) py-(--fp-space-12) text-left break-keep text-(--fp-text-primary)"
          @click="emit('ask', example)"
        >
          {{ example }}
          <AppIcon class="shrink-0 text-(--fp-text-secondary)" name="chevron-right" :size="18" />
        </button>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.art {
  width: 140px;
  height: 140px;
}

/* 높이가 낮은 화면에서는 예시 질문이 밀리지 않게 그림을 줄인다 */
@media (max-height: 700px) {
  .art {
    width: 80px;
    height: 80px;
  }
}

.example:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
