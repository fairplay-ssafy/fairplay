<script setup lang="ts">
import { computed, ref } from 'vue'

import { sportArtOf } from './sportArt'

/**
 * 시설 대표 사진. 사진이 없거나 불러오지 못하면 종목 그림을, 전용 그림이 없는 종목(체육관 등)은 경기장 그림을 보여 준다.
 * 장식이라 대체 텍스트가 없다. 크기는 쓰는 쪽이 class로 정한다
 */
const { imageUrl, sports } = defineProps<{ imageUrl: string | null; sports: readonly string[] }>()

// 핀 선택 카드는 인스턴스가 재사용되므로, 실패 여부가 아니라 실패한 URL을 기억한다
const brokenImageUrl = ref<string | null>(null)

const art = computed(() => sportArtOf(sports))
</script>

<template>
  <!-- :key로 img를 새로 만들어, 핀을 바꿨을 때 이전 시설 사진이 남지 않게 한다 -->
  <img
    v-if="imageUrl && imageUrl !== brokenImageUrl"
    :key="imageUrl"
    :src="imageUrl"
    alt=""
    loading="lazy"
    class="shrink-0 rounded-(--fp-radius-md) bg-(--fp-bg-muted) object-cover"
    @error="brokenImageUrl = ($event.target as HTMLImageElement).getAttribute('src')"
  />
  <div
    v-else
    class="shrink-0 rounded-(--fp-radius-md) bg-(--fp-bg-muted) p-(--fp-space-8)"
    aria-hidden="true"
  >
    <img :src="art" alt="" class="size-full object-contain" />
  </div>
</template>
