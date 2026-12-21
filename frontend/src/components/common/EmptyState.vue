<script setup lang="ts">
import AppIcon, { type IconName } from './AppIcon.vue'

/** 버튼이 있으면 기본 슬롯에 AppButton(secondary, medium)을 넣는다. 세로 위치는 쓰는 쪽이 정한다 */
defineProps<{ icon: IconName; title: string; description: string }>()
</script>

<template>
  <div
    class="flex flex-col items-center gap-(--fp-space-12) px-(--fp-space-40) text-center break-keep"
  >
    <AppIcon class="mb-(--fp-space-4) text-(--fp-text-secondary)" :name="icon" :size="36" />
    <h2 class="type-title-s text-(--fp-text-primary)">{{ title }}</h2>
    <p class="type-body-s text-(--fp-text-primary)">{{ description }}</p>
    <slot />
  </div>
</template>
