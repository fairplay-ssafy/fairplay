<script setup lang="ts">
import { computed, useId } from 'vue'

import OverlayBase from './OverlayBase.vue'

/**
 * 본문은 기본 슬롯, 버튼은 #actions에 AppButton을 w-full로 넣는다 (위에서 아래로 쌓인다).
 * tag: 제목 옆 작은 태그 (예: 테스트 결제창의 "시연용"). 시트 이름에 제목과 함께 들어간다.
 * loading: 요청 중. Esc와 바깥 클릭으로 닫히지 않는다. 버튼의 loading·disabled는 쓰는 쪽이 준다
 */
const {
  title,
  description,
  tag,
  loading = false,
} = defineProps<{ title: string; description?: string; tag?: string; loading?: boolean }>()
const open = defineModel<boolean>('open', { required: true })

const titleId = useId()
const descriptionId = useId()
const tagId = useId()
const labelledby = computed(() => (tag ? `${titleId} ${tagId}` : titleId))
</script>

<template>
  <OverlayBase
    v-model:open="open"
    placement="bottom"
    :labelledby="labelledby"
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
        <div class="flex flex-wrap items-center gap-x-(--fp-space-8) gap-y-(--fp-space-4)">
          <h2 :id="titleId" class="type-title-s">{{ title }}</h2>
          <span
            v-if="tag"
            :id="tagId"
            class="type-label shrink-0 rounded-(--fp-radius-full) bg-(--fp-bg-muted) px-(--fp-space-8) py-(--fp-space-2) text-(--fp-text-secondary)"
          >
            {{ tag }}
          </span>
        </div>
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
