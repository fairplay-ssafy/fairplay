<script setup lang="ts">
import { computed, ref } from 'vue'

import ballArt from '@/assets/sport-ball.webp'
import poolArt from '@/assets/sport-pool.webp'
import shuttleArt from '@/assets/sport-shuttle.webp'
import tennisArt from '@/assets/sport-tennis.webp'

/**
 * 시설 대표 사진. 사진이 없거나 불러오지 못하면 종목 그림을, 그림이 없는 종목이면 회색 칸을 보여 준다.
 * 장식이라 대체 텍스트가 없다. 크기는 쓰는 쪽이 class로 정한다
 */
const { imageUrl, sports } = defineProps<{ imageUrl: string | null; sports: readonly string[] }>()

const sportArt: Record<string, string> = {
  테니스장: tennisArt,
  피클볼장: tennisArt,
  풋살장: ballArt,
  축구장: ballArt,
  배드민턴장: shuttleArt,
  수영장: poolArt,
}

// 핀 선택 카드는 인스턴스가 재사용되므로, 실패 여부가 아니라 실패한 URL을 기억한다
const brokenImageUrl = ref<string | null>(null)

const art = computed(() => sports.map((sport) => sportArt[sport]).find(Boolean))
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
    <img v-if="art" :src="art" alt="" class="size-full object-contain" />
  </div>
</template>
