<script setup lang="ts">
import { useId } from 'vue'

import AppButton from './AppButton.vue'
import OverlayBase from './OverlayBase.vue'

/**
 * 확인을 눌러도 스스로 닫지 않는다. 요청에 성공하면 화면이 open을 끈다.
 * loading: 요청 중. 닫히지 않고 confirm도 다시 나가지 않는다
 * description: 줄을 나누려면 \n을 넣는다
 */
const {
  title,
  description,
  confirmLabel,
  cancelLabel = '돌아가기',
  loading = false,
} = defineProps<{
  title: string
  description: string
  confirmLabel: string
  cancelLabel?: string
  loading?: boolean
}>()
const open = defineModel<boolean>('open', { required: true })
const emit = defineEmits<{ confirm: [] }>()

const titleId = useId()
const descriptionId = useId()
</script>

<template>
  <OverlayBase
    v-model:open="open"
    placement="center"
    :labelledby="titleId"
    :describedby="descriptionId"
    :loading="loading"
  >
    <div class="p-(--fp-space-24)">
      <h2 :id="titleId" class="type-title-s">{{ title }}</h2>
      <p
        :id="descriptionId"
        class="type-body-s mt-(--fp-space-8) whitespace-pre-line text-(--fp-text-secondary)"
      >
        {{ description }}
      </p>
      <!-- 폭을 반씩 나누되 글자가 한 줄에 안 들어가면 그 버튼을 넓히고, 그래도 모자라면 위아래로 놓는다 -->
      <div class="mt-(--fp-space-20) flex flex-wrap gap-(--fp-space-8)">
        <AppButton
          class="min-w-max flex-1"
          variant="secondary"
          :disabled="loading"
          @click="open = false"
        >
          {{ cancelLabel }}
        </AppButton>
        <AppButton
          class="min-w-max flex-1"
          variant="danger"
          :loading="loading"
          @click="emit('confirm')"
        >
          {{ confirmLabel }}
        </AppButton>
      </div>
    </div>
  </OverlayBase>
</template>
