<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, shallowRef } from 'vue'
import { RouterLink } from 'vue-router'

import { getFavoriteFacilities } from '@/api/favorite'
import { ApiError, type FacilitySummary } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'
import { useAuthStore } from '@/stores/useAuthStore'

/**
 * 홈 "즐겨찾는 시설". 로그인했을 때만 그리고, 사용자가 바뀌면 HomeView가 :key로 새로 만든다.
 * 들어올 때 한 번만 조회한다. 응답 전이거나 실패하면 아무것도 그리지 않는다 (홈의 부가 영역, adr/62)
 */
const PREVIEW_COUNT = 2

const auth = useAuthStore()

const items = shallowRef<FacilitySummary[] | null>(null)
const preview = computed(() => items.value?.slice(0, PREVIEW_COUNT) ?? [])

// 화면을 벗어난 뒤 늦게 온 응답은 버린다 (다른 사용자의 로그인 상태를 바꾸지 않게)
let isDisposed = false
onBeforeUnmount(() => {
  isDisposed = true
})

onMounted(async () => {
  try {
    const response = await getFavoriteFacilities()
    if (!isDisposed) items.value = response.items
  } catch (reason) {
    // 세션이 끊겼으면 로그인 화면으로 보내지 않고 비로그인으로만 바꾼다 (홈은 공개 화면)
    if (!isDisposed && reason instanceof ApiError && reason.code === 'UNAUTHORIZED') {
      auth.markSignedOut()
    }
  }
})
</script>

<template>
  <section v-if="items" class="mt-(--fp-space-20)" aria-labelledby="home-favorites">
    <div
      class="flex min-h-[44px] items-center justify-between gap-(--fp-space-12) px-(--fp-space-20)"
    >
      <h2 id="home-favorites" class="type-body-m-strong text-(--fp-text-primary)">즐겨찾는 시설</h2>
      <RouterLink
        v-if="items.length > 0"
        :to="{ name: 'search', query: { favorite: 'true' } }"
        class="type-caption-strong flex min-h-[44px] shrink-0 items-center rounded-(--fp-radius-sm) text-(--fp-text-brand) focus-visible:outline-2 focus-visible:outline-(--fp-border-brand)"
      >
        전체 보기 <span aria-hidden="true">&nbsp;›</span>
      </RouterLink>
    </div>

    <ul
      v-if="preview.length > 0"
      class="mt-(--fp-space-8) flex flex-col gap-(--fp-space-12) px-(--fp-space-20)"
    >
      <li v-for="item in preview" :key="item.facilityId">
        <FacilityCard
          :item="item"
          hide-distance
          :to="{ name: 'facility-detail', params: { facilityId: item.facilityId } }"
        />
      </li>
    </ul>

    <!-- 배경 그림은 장식이다 -->
    <div v-else class="empty-art py-(--fp-space-24)">
      <EmptyState
        icon="star"
        title="즐겨찾는 시설이 없어요"
        description="시설 화면에서 ☆를 누르면 여기에 모여요"
      >
        <AppButton
          variant="secondary"
          size="medium"
          :to="{ name: 'search', query: { sort: 'distance', radiusKm: '2' } }"
        >
          주변 시설 둘러보기
        </AppButton>
      </EmptyState>
    </div>
  </section>
</template>

<style scoped>
/* 선 그림을 네 모서리에 나눠 둔다. 가운데 글자·버튼과 겹치지 않는 크기다 */
.empty-art {
  background-image:
    url('@/assets/favorites-empty-shuttle.webp'), url('@/assets/favorites-empty-football.webp'),
    url('@/assets/favorites-empty-tennis.webp'), url('@/assets/favorites-empty-pool.webp');
  background-position:
    left var(--fp-space-24) top var(--fp-space-8),
    right var(--fp-space-8) top var(--fp-space-8),
    left var(--fp-space-4) bottom var(--fp-space-4),
    right var(--fp-space-4) bottom var(--fp-space-8);
  background-size:
    52px auto,
    112px auto,
    72px auto,
    100px auto;
  background-repeat: no-repeat;
}
</style>
