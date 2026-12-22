<script setup lang="ts">
import { ref, watch } from 'vue'

import type { PaymentScenario } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import BottomSheet from '@/components/common/BottomSheet.vue'
import { formatPrice } from '@/utils/format'

/**
 * 테스트 결제창 (Figma Design PAY-b). 결제 결과를 골라 submit으로 알리기만 하고, 요청·닫기는 쓰는 쪽이 한다.
 * amount: 결제 금액(원). loading: 요청 중 (시트와 버튼을 함께 막는다).
 * errorMessage: 다시 시도할 수 있는 오류의 서버 message. 시트를 열어 둔 채 버튼 위에 보여 준다
 */
const {
  amount,
  loading = false,
  errorMessage = null,
} = defineProps<{ amount: number; loading?: boolean; errorMessage?: string | null }>()
const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{ submit: [scenario: PaymentScenario] }>()

const options: { value: PaymentScenario; label: string; description: string }[] = [
  { value: 'APPROVE', label: '결제 승인', description: '바로 확정돼요' },
  {
    value: 'FAIL',
    label: '결제 실패',
    description: '자리는 그대로, 기한 안에 다시 결제할 수 있어요',
  },
  { value: 'DELAY', label: '응답 지연', description: '결제사 응답이 늦게 오는 상황을 재현해요' },
]

const scenario = ref<PaymentScenario>('APPROVE')

// 열 때마다 기본값(결제 승인)으로 돌린다
watch(open, (isOpen) => {
  if (isOpen) scenario.value = 'APPROVE'
})
</script>

<template>
  <BottomSheet
    v-model:open="open"
    title="테스트 결제창"
    tag="시연용"
    description="실제 돈은 나가지 않아요. 결제 결과를 골라 주세요"
    :loading="loading"
  >
    <div
      class="flex items-center justify-between gap-(--fp-space-12) rounded-(--fp-radius-md) bg-(--fp-bg-subtle) px-(--fp-space-12) py-(--fp-space-12)"
    >
      <span class="type-body-s text-(--fp-text-secondary)">결제 금액</span>
      <span class="type-body-m-strong text-(--fp-text-primary)">{{ formatPrice(amount) }}</span>
    </div>

    <fieldset :disabled="loading" class="flex flex-col gap-(--fp-space-8)">
      <legend class="sr-only">결제 결과</legend>
      <label
        v-for="option in options"
        :key="option.value"
        class="option"
        :class="{ 'option-selected': scenario === option.value }"
      >
        <input
          v-model="scenario"
          type="radio"
          name="test-payment-scenario"
          :value="option.value"
          class="peer sr-only"
        />
        <span class="radio" aria-hidden="true"></span>
        <span class="flex min-w-0 flex-col gap-(--fp-space-2)">
          <span class="type-body-m-strong text-(--fp-text-primary)">{{ option.label }}</span>
          <span class="type-caption text-(--fp-text-secondary)">{{ option.description }}</span>
        </span>
      </label>
    </fieldset>

    <template #actions>
      <p
        v-if="errorMessage"
        role="alert"
        class="type-caption-strong break-keep text-(--fp-text-danger)"
      >
        {{ errorMessage }}
      </p>
      <AppButton class="w-full" :loading="loading" @click="emit('submit', scenario)">
        이 결과로 결제하기
      </AppButton>
    </template>
  </BottomSheet>
</template>

<style scoped>
.option {
  display: flex;
  align-items: center;
  gap: var(--fp-space-12);
  min-height: 76px;
  padding: var(--fp-space-12) var(--fp-space-16);
  border: 1px solid var(--fp-border-default);
  border-radius: var(--fp-radius-md);
  background: var(--fp-bg-default);
  word-break: keep-all;
  cursor: pointer;
}

.option-selected {
  border-color: var(--fp-border-brand);
  background: var(--fp-brand-subtle);
}

fieldset:disabled .option {
  cursor: default;
}

/* 시안: 고르지 않은 것은 테두리 원, 고른 것은 가운데 brand 점만 */
.radio {
  position: relative;
  flex-shrink: 0;
  width: 20px;
  height: 20px;
  border: 1px solid var(--fp-border-strong);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
}

.peer:checked + .radio {
  border-color: transparent;
  background: transparent;
}

.peer:checked + .radio::after {
  content: '';
  position: absolute;
  inset: var(--fp-space-4);
  border-radius: var(--fp-radius-full);
  background: var(--fp-brand-primary);
}

.peer:focus-visible + .radio {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
