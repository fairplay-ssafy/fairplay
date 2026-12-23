<script setup lang="ts">
import { RouterLink } from 'vue-router'

import AppIcon from '@/components/common/AppIcon.vue'

/** 시설 상세의 "AI에게 물어보기" 진입점. 탭과 상관없이 탭 패널 맨 위에 둔다 */
defineProps<{ facilityId: number }>()
</script>

<template>
  <RouterLink
    :to="{ name: 'facility-rules', params: { facilityId } }"
    class="ai-card mx-(--fp-space-20) mt-(--fp-space-12) flex shrink-0 items-center gap-(--fp-space-12) rounded-(--fp-radius-lg) bg-(--fp-brand-subtle) p-(--fp-space-12)"
  >
    <span
      class="flex size-[40px] shrink-0 items-center justify-center rounded-(--fp-radius-md) bg-(--fp-brand-primary) text-(--fp-text-inverse)"
    >
      <AppIcon name="sparkles" :size="22" />
    </span>
    <span class="min-w-0 flex-1">
      <span class="type-body-m-strong block text-(--fp-brand-on-subtle)">AI에게 물어보기</span>
      <span class="type-caption block break-keep text-(--fp-text-secondary)">
        취소·환불 규정, 바로 답해 드려요
      </span>
    </span>
    <AppIcon class="text-(--fp-brand-on-subtle)" name="chevron-right" :size="18" />
  </RouterLink>
</template>

<style scoped>
.ai-card:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
