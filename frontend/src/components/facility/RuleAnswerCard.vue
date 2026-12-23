<script setup lang="ts">
import { computed } from 'vue'

import type { RuleSource } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'

import { splitRuleAnswer } from './ruleAnswer'

/** 근거를 찾은 답: 결론 → 조건 → 앱 정책 → 접어 둔 근거 원문 */
const { answer, sources } = defineProps<{ answer: string; sources: readonly RuleSource[] }>()

const parts = computed(() => splitRuleAnswer(answer))
</script>

<template>
  <p v-if="parts.plain !== null" class="type-body-m source-text text-(--fp-text-primary)">
    {{ parts.plain }}
  </p>
  <template v-else>
    <p class="type-title-s source-text text-(--fp-text-primary)">{{ parts.headline }}</p>
    <ul
      v-if="parts.bullets.length"
      class="type-body-m mt-(--fp-space-8) flex list-disc flex-col gap-(--fp-space-4) pl-(--fp-space-20) text-(--fp-text-primary)"
    >
      <li v-for="(bullet, index) in parts.bullets" :key="index" class="source-text">
        {{ bullet }}
      </li>
    </ul>
  </template>

  <div
    v-if="parts.policy"
    class="mt-(--fp-space-12) rounded-(--fp-radius-md) bg-(--fp-status-pending-bg) p-(--fp-space-12)"
  >
    <p class="type-caption-strong text-(--fp-status-pending-fg)">FairPlay 모의 예약 정책</p>
    <p class="type-caption source-text mt-(--fp-space-4) text-(--fp-text-primary)">
      {{ parts.policy }}
    </p>
  </div>

  <details class="sources mt-(--fp-space-12) border-t border-(--fp-border-default)">
    <summary
      class="type-body-s-strong flex min-h-[44px] cursor-pointer items-center gap-(--fp-space-4) text-(--fp-brand-on-subtle)"
    >
      근거 원문 보기
      <AppIcon class="chevron" name="chevron-right" :size="16" />
    </summary>
    <ul
      class="flex flex-col gap-(--fp-space-12) rounded-(--fp-radius-md) bg-(--fp-brand-subtle) p-(--fp-space-12)"
    >
      <li v-for="(source, index) in sources" :key="index">
        <p class="type-caption-strong wrap-anywhere break-keep text-(--fp-brand-on-subtle)">
          {{ source.title }}
        </p>
        <blockquote class="type-caption source-text mt-(--fp-space-4) text-(--fp-brand-on-subtle)">
          {{ source.excerpt }}
        </blockquote>
      </li>
    </ul>
  </details>
</template>

<style scoped>
/* 원문의 줄바꿈·탭은 살리되, 탭과 긴 낱말이 360px을 넘지 않게 한다 */
.source-text {
  white-space: pre-wrap;
  tab-size: 2;
  word-break: keep-all;
  overflow-wrap: anywhere;
}

summary {
  list-style: none;
}

summary::-webkit-details-marker {
  display: none;
}

summary:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.chevron {
  transform: rotate(90deg);
}

.sources[open] .chevron {
  transform: rotate(-90deg);
}
</style>
