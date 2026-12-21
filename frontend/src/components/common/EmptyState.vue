<script setup lang="ts">
import AppIcon, { type IconName } from './AppIcon.vue'

/** 버튼이 있으면 기본 슬롯에 AppButton(secondary, medium)을 넣는다. 세로 위치는 쓰는 쪽이 정한다 */
defineProps<{ icon: IconName; title: string; description: string }>()
</script>

<template>
  <!-- 띄어쓰기 없는 긴 글자도 화면을 넘지 않게 wrap-anywhere로 끊는다. 평소에는 단어 단위(keep-all)다 -->
  <div
    class="flex flex-col items-center gap-(--fp-space-12) px-(--fp-space-40) text-center wrap-anywhere break-keep"
  >
    <AppIcon class="mb-(--fp-space-4) text-(--fp-text-secondary)" :name="icon" :size="36" />
    <h2 class="type-title-s text-(--fp-text-primary)">{{ title }}</h2>
    <p class="type-body-s text-(--fp-text-primary)">{{ description }}</p>
    <slot />
  </div>
</template>
