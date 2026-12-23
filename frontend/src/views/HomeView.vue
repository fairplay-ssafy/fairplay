<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'

import AppHeader from '@/components/common/AppHeader.vue'
import AppIcon from '@/components/common/AppIcon.vue'
import HomeFavorites from '@/components/facility/HomeFavorites.vue'
import HomeNearbyMap from '@/components/facility/HomeNearbyMap.vue'
import HomeActiveReservations from '@/components/reservation/HomeActiveReservations.vue'
import { SPORT_CHIPS } from '@/constants/sports'
import { useAuthStore } from '@/stores/useAuthStore'

const auth = useAuthStore()

/** 이름은 로그인을 확인한 뒤에만 붙인다. 확인 전(idle·unknown)과 비로그인은 이름 없이 */
const greeting = computed(() =>
  auth.status === 'signedIn'
    ? `${auth.displayName} 님, 오늘은 어디서 운동할까요?`
    : '오늘은 어디서 운동할까요?',
)
</script>

<template>
  <AppHeader />
  <main class="flex flex-col pb-(--fp-space-24)">
    <!-- 띄어쓰기 없는 긴 이름도 화면을 넘지 않게 wrap-anywhere로 끊는다 -->
    <h2
      class="type-title-s mt-(--fp-space-20) px-(--fp-space-20) wrap-anywhere break-keep text-(--fp-text-primary)"
    >
      {{ greeting }}
    </h2>

    <!-- 입력칸이 아니라 검색 화면으로 가는 링크다 (Design 핫스팟 "이동 · 시설 검색") -->
    <RouterLink
      :to="{ name: 'search' }"
      class="mx-(--fp-space-20) mt-(--fp-space-16) flex h-[48px] items-center gap-(--fp-space-12) rounded-(--fp-radius-full) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) text-(--fp-text-secondary)"
    >
      <AppIcon name="search" :size="18" />
      <span class="type-body-m truncate">시설, 지역, 종목으로 찾기</span>
    </RouterLink>

    <!-- 결제 필요 카드 (#62). 다른 사용자의 카드가 남지 않게 로그인했을 때만 그리고, 사용자가 바뀌면 새로 만든다 -->
    <HomeActiveReservations
      v-if="auth.status === 'signedIn' && auth.user"
      :key="auth.user.userId"
    />

    <!-- 한 줄 가로 스크롤. 누르는 영역은 44px, 보이는 칩은 36px -->
    <nav aria-label="종목" class="mt-(--fp-space-12) overflow-x-auto [scrollbar-width:none]">
      <ul class="flex w-max gap-(--fp-space-8) px-(--fp-space-20)">
        <li v-for="chip in SPORT_CHIPS" :key="chip.label">
          <RouterLink
            v-if="chip.sport"
            :to="{ name: 'search', query: { sport: chip.sport } }"
            class="chip-target flex h-[44px] items-center"
          >
            <span class="chip type-body-s-strong">{{ chip.label }}</span>
          </RouterLink>
          <!-- 홈은 종목으로 거르지 않으므로 "전체"는 선택 표시만 하고 이동하지 않는다 -->
          <button
            v-else
            type="button"
            aria-pressed="true"
            class="chip-target flex h-[44px] items-center"
          >
            <span class="chip chip-selected type-body-s-strong">{{ chip.label }}</span>
          </button>
        </li>
      </ul>
    </nav>

    <!-- 지도 미리보기 (#42). 비로그인에게도 보인다 -->
    <HomeNearbyMap />

    <!-- 즐겨찾는 시설 (#43). 결제 필요 카드처럼 로그인했을 때만 그리고, 사용자가 바뀌면 새로 만든다 -->
    <HomeFavorites
      v-if="auth.status === 'signedIn' && auth.user"
      :key="`favorites-${auth.user.userId}`"
    />
  </main>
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

.chip-selected {
  border-color: var(--fp-brand-primary);
  background: var(--fp-brand-primary);
  color: var(--fp-text-inverse);
}
</style>
