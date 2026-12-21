<script setup lang="ts">
import { useId } from 'vue'

import OverlayBase from './OverlayBase.vue'

/**
 * 본문은 기본 슬롯, 버튼은 #actions에 AppButton을 w-full로 넣는다 (위에서 아래로 쌓인다).
 * loading: 요청 중. Esc와 바깥 클릭으로 닫히지 않는다. 버튼의 loading·disabled는 쓰는 쪽이 준다
 */
const {
  title,
  description,
  loading = false,
} = defineProps<{ title: string; description?: string; loading?: boolean }>()
const open = defineModel<boolean>('open', { required: true })

const titleId = useId()
const descriptionId = useId()
</script>

<template>
  <OverlayBase
    v-model:open="open"
    placement="bottom"
    :labelledby="titleId"
    :describedby="description ? descriptionId : undefined"
    :loading="loading"
  >
    <div
      class="flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pt-(--fp-space-8) pb-(--fp-space-24)"
    >
      <!-- 장식이다. 끌어서 닫는 동작은 없다 -->
      <div
        class="h-(--fp-space-4) w-[36px] shrink-0 self-center rounded-(--fp-radius-full) bg-(--fp-border-strong)"
      ></div>
      <div>
        <h2 :id="titleId" class="type-title-s">{{ title }}</h2>
        <p
          v-if="description"
          :id="descriptionId"
          class="type-body-s mt-(--fp-space-4) text-(--fp-text-secondary)"
        >
          {{ description }}
        </p>
      </div>
      <slot />
      <div v-if="$slots.actions" class="flex flex-col gap-(--fp-space-16)">
        <slot name="actions" />
      </div>
    </div>
  </OverlayBase>
</template>
