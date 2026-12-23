<script setup lang="ts">
import type { AiChatResponse, FacilitySummary } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'
import RuleAnswerCard from '@/components/facility/RuleAnswerCard.vue'

import { searchLabels } from './aiChat'

/** AI의 답 하나: 시설 목록, 이용 규정, 안내·되묻기 */
const { response, today } = defineProps<{
  response: AiChatResponse
  /** yyyy-MM-dd. 카드의 "오늘 빈자리" 문구를 가른다 */
  today: string
}>()
const emit = defineEmits<{ ask: [question: string] }>()

function detailRoute(item: FacilitySummary) {
  const date = response.type === 'FACILITIES' ? response.search.date : today
  return {
    name: 'facility-detail',
    params: { facilityId: item.facilityId },
    query: date === today ? {} : { date },
  }
}

function callOffice(phone: string): void {
  window.location.href = `tel:${phone}`
}
</script>

<template>
  <div class="flex min-w-0 flex-col gap-(--fp-space-8)">
    <ul
      v-if="response.type !== 'RULE' && response.search"
      aria-label="검색 조건"
      class="flex flex-wrap gap-(--fp-space-4)"
    >
      <li
        v-for="label in searchLabels(response.search)"
        :key="label"
        class="type-caption rounded-(--fp-radius-full) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-12) py-(--fp-space-4) text-(--fp-text-secondary)"
      >
        {{ label }}
      </li>
    </ul>

    <template v-if="response.type === 'RULE'">
      <p class="type-caption wrap-anywhere break-keep text-(--fp-text-secondary)">
        {{ response.message }}
      </p>
      <div class="card">
        <RuleAnswerCard
          v-if="response.rule.answered"
          :answer="response.rule.answer"
          :sources="response.rule.sources"
        />
        <template v-else>
          <p class="type-body-m break-keep text-(--fp-text-primary)">
            이 시설의 규정 문서에서 관련 내용을 찾지 못했어요. 관리사무소에 직접 확인해 주세요.
          </p>
          <AppButton
            v-if="response.rule.phone"
            variant="secondary"
            size="medium"
            class="mt-(--fp-space-12) w-full"
            @click="callOffice(response.rule.phone)"
          >
            관리사무소에 문의하기
          </AppButton>
        </template>
      </div>
      <p class="type-caption break-keep text-(--fp-text-secondary)">
        {{
          response.rule.answered
            ? 'AI 답변은 참고용이에요. 정확한 내용은 원문 규정을 확인해 주세요'
            : '규정 문서에 없는 내용은 추측해서 답하지 않아요'
        }}
      </p>
    </template>

    <template v-else>
      <p class="card type-title-s wrap-anywhere break-keep text-(--fp-text-primary)">
        {{ response.message }}
      </p>

      <ul v-if="response.type === 'FACILITIES'" class="flex flex-col gap-(--fp-space-8)">
        <li v-for="item in response.items" :key="item.facilityId">
          <FacilityCard
            :item="item"
            :other-date="response.search.date !== today"
            :to="detailRoute(item)"
          />
        </li>
      </ul>

      <ul v-else-if="response.choices.length" class="flex flex-wrap gap-(--fp-space-8)">
        <li v-for="choice in response.choices" :key="choice">
          <button
            type="button"
            class="choice type-body-s-strong min-h-[44px] cursor-pointer rounded-(--fp-radius-full) border border-(--fp-border-strong) bg-(--fp-bg-default) px-(--fp-space-16) break-keep text-(--fp-text-primary)"
            @click="emit('ask', choice)"
          >
            {{ choice }}
          </button>
        </li>
      </ul>
    </template>
  </div>
</template>

<style scoped>
.card {
  min-width: 0;
  padding: var(--fp-space-16);
  border: 1px solid var(--fp-border-default);
  border-radius: var(--fp-radius-lg);
  background: var(--fp-bg-default);
}

.choice:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
