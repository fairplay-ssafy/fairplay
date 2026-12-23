<script setup lang="ts">
import AppIcon from '@/components/common/AppIcon.vue'
import { sportArtOf } from '@/components/common/sportArt'

/**
 * 질문하기 전 첫 화면. 들어온 곳에 따라 소개가 다르다: AI 탭은 "찾아 주기", 시설 페이지는 "알려 주기".
 * facility를 주면 시설 쪽이다
 */
const { facility = null } = defineProps<{
  facility?: { name: string; sports: readonly string[] } | null
}>()
const emit = defineEmits<{ ask: [question: string] }>()

const FACILITY_EXAMPLES = [
  { text: '비 오면 환불되나요?', sport: null },
  { text: '취소는 언제까지 할 수 있나요?', sport: null },
  { text: '노쇼하면 어떻게 되나요?', sport: null },
]
const SEARCH_EXAMPLES = [
  { text: '내일 역삼동에서 테니스 칠 수 있나요?', sport: '테니스장' },
  { text: '주말에 마포구 풋살장 있나요?', sport: '풋살장' },
  { text: '오늘 저녁 배드민턴 자리 있나요?', sport: '배드민턴장' },
]
</script>

<template>
  <section class="flex flex-1 flex-col items-center text-center">
    <p
      v-if="facility"
      class="type-title-s flex max-w-full items-center gap-(--fp-space-8) rounded-(--fp-radius-full) bg-(--fp-brand-subtle) px-(--fp-space-20) py-(--fp-space-12) text-(--fp-brand-on-subtle)"
    >
      <AppIcon class="shrink-0" name="map-pin" :size="28" />
      <span class="min-w-0 wrap-anywhere break-keep">{{ facility.name }}</span>
    </p>

    <div class="flex flex-1 flex-col items-center justify-center py-(--fp-space-16)">
      <div class="relative px-(--fp-space-24)">
        <img v-if="facility" :src="sportArtOf(facility.sports)" alt="" class="art object-contain" />
        <div v-else class="flex items-end justify-center">
          <img :src="sportArtOf(['풋살장'])" alt="" class="art-side -rotate-12 object-contain" />
          <img :src="sportArtOf(['테니스장'])" alt="" class="art object-contain" />
          <img :src="sportArtOf(['배드민턴장'])" alt="" class="art-side rotate-12 object-contain" />
        </div>
        <AppIcon
          class="absolute top-0 right-0 text-(--fp-brand-primary)"
          name="sparkles"
          :size="24"
        />
      </div>
      <h2 class="type-title-m mt-(--fp-space-16) break-keep text-(--fp-text-primary)">
        <template v-if="facility">이 시설,<br />궁금한 걸 물어보세요</template>
        <template v-else>어디서 운동할지<br />찾아 드릴게요</template>
      </h2>
      <p class="type-body-s mt-(--fp-space-8) break-keep text-(--fp-text-secondary)">
        <template v-if="facility"
          >시설 안내문을 근거로 답하고<br />원문도 함께 보여 드려요</template
        >
        <template v-else>날짜·동네·종목을 말하면<br />빈자리 있는 곳을 골라 드려요</template>
      </p>
    </div>

    <ul aria-label="예시 질문" class="flex w-full flex-col gap-(--fp-space-8)">
      <li v-for="example in facility ? FACILITY_EXAMPLES : SEARCH_EXAMPLES" :key="example.text">
        <button
          type="button"
          class="example type-body-m flex min-h-[52px] w-full cursor-pointer items-center gap-(--fp-space-12) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) py-(--fp-space-12) text-left break-keep text-(--fp-text-primary)"
          @click="emit('ask', example.text)"
        >
          <img
            v-if="example.sport"
            :src="sportArtOf([example.sport])"
            alt=""
            class="size-[28px] shrink-0 object-contain"
          />
          <span class="min-w-0 flex-1">{{ example.text }}</span>
          <AppIcon class="shrink-0 text-(--fp-text-secondary)" name="chevron-right" :size="18" />
        </button>
      </li>
    </ul>

    <p class="type-caption mt-(--fp-space-12) break-keep text-(--fp-text-secondary)">
      {{ facility ? '근처 다른 시설도 찾아 드려요' : '시설 이용 규정도 물어볼 수 있어요' }}
    </p>
  </section>
</template>

<style scoped>
.art {
  width: 130px;
  height: 130px;
}

.art-side {
  width: 72px;
  height: 72px;
}

/* 높이가 낮은 화면에서는 예시 질문이 밀리지 않게 그림을 줄인다 */
@media (max-height: 700px) {
  .art {
    width: 72px;
    height: 72px;
  }

  .art-side {
    width: 44px;
    height: 44px;
  }
}

.example:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
