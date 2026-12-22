<script setup lang="ts">
import { RouterLink, type LocationQueryRaw } from 'vue-router'

import AppIcon from '@/components/common/AppIcon.vue'
import { useRecentSearches } from '@/composables/useRecentSearches'

/** 검색 조건이 없는 검색 화면 (Figma Design SEARCH a): 최근 검색, 바로 찾기, 검색 예시 */
const { terms, add, clear } = useRecentSearches()

const shortcuts: { label: string; query: LocationQueryRaw }[] = [
  { label: '내 위치 주변 시설 보기', query: { sort: 'distance' } },
  { label: '지금 빈자리 있는 곳만 보기', query: { sort: 'distance', available: 'true' } },
  // 즐겨찾기 결과는 #43에서 처리한다
  { label: '즐겨찾는 시설', query: { favorite: 'true' } },
]

const examples = ['지역 + 종목 · 강남 풋살', '시설 이름 · 구립 역삼 풋살장', '종목만 · 배드민턴']
</script>

<template>
  <div class="flex flex-col gap-(--fp-space-24) pt-(--fp-space-12) pb-(--fp-space-24)">
    <section v-if="terms.length > 0" aria-labelledby="recent-search-title">
      <div class="flex items-center justify-between gap-(--fp-space-12) px-(--fp-space-20)">
        <h2 id="recent-search-title" class="type-body-m-strong text-(--fp-text-primary)">
          최근 검색
        </h2>
        <button
          type="button"
          class="type-caption-strong flex h-[44px] shrink-0 cursor-pointer items-center text-(--fp-text-brand) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
          @click="clear"
        >
          전체 삭제
        </button>
      </div>
      <!-- 한 줄 가로 스크롤. 누르는 영역은 44px, 보이는 칩은 36px -->
      <div class="overflow-x-auto [scrollbar-width:none]">
        <ul class="flex w-max gap-(--fp-space-8) px-(--fp-space-20)">
          <li v-for="term in terms" :key="term">
            <RouterLink
              :to="{ name: 'search', query: { q: term } }"
              class="chip-target flex h-[44px] items-center"
              @click="add(term)"
            >
              <span class="chip type-body-s-strong">
                <span class="max-w-[200px] truncate">{{ term }}</span>
              </span>
            </RouterLink>
          </li>
        </ul>
      </div>
    </section>

    <section aria-labelledby="shortcut-title" class="px-(--fp-space-20)">
      <h2 id="shortcut-title" class="type-body-m-strong text-(--fp-text-primary)">바로 찾기</h2>
      <ul class="mt-(--fp-space-4)">
        <li v-for="item in shortcuts" :key="item.label">
          <RouterLink
            :to="{ name: 'search', query: item.query }"
            class="flex min-h-[48px] items-center gap-(--fp-space-12) text-(--fp-text-secondary) focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-(--fp-border-brand)"
          >
            <AppIcon name="search" :size="18" />
            <span class="type-body-m-strong break-keep text-(--fp-text-primary)">{{
              item.label
            }}</span>
          </RouterLink>
        </li>
      </ul>
    </section>

    <section
      aria-labelledby="search-example-title"
      class="mx-(--fp-space-20) rounded-(--fp-radius-md) bg-(--fp-brand-subtle) p-(--fp-space-16)"
    >
      <h2 id="search-example-title" class="type-body-s-strong text-(--fp-brand-on-subtle)">
        이렇게 찾아보세요
      </h2>
      <ul class="mt-(--fp-space-8) flex flex-col gap-(--fp-space-4)">
        <li
          v-for="example in examples"
          :key="example"
          class="type-body-s break-keep text-(--fp-brand-on-subtle)"
        >
          {{ example }}
        </li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.chip {
  display: flex;
  align-items: center;
  height: 36px;
  padding-inline: var(--fp-space-16);
  border: 1px solid var(--fp-border-strong);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
  color: var(--fp-text-secondary);
  white-space: nowrap;
}

/* 줄이 overflow-x-auto라 누르는 영역 밖의 포커스 테두리는 잘린다. 보이는 칩 둘레에 그린다 */
.chip-target:focus-visible {
  outline: none;
}

.chip-target:focus-visible .chip {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
