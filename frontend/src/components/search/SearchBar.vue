<script setup lang="ts">
import { onMounted, ref, useTemplateRef, watch } from 'vue'
import {
  isNavigationFailure,
  NavigationFailureType,
  useRoute,
  useRouter,
  type LocationQuery,
} from 'vue-router'

import AppIcon from '@/components/common/AppIcon.vue'
import { useGoBack } from '@/composables/useGoBack'
import { useRecentSearches } from '@/composables/useRecentSearches'

/**
 * 검색 화면 위쪽의 뒤로 버튼 + 검색창 (Figma Design SEARCH c·d).
 * initialValue: 지금 검색 조건(검색어 또는 종목 이름). 바뀌면 입력값도 바꾼다.
 * 제출하면 `/search?q=…`로 이동한다. 종목(sport)과 즐겨찾기(favorite)는 빼고 필터는 남긴다 (adr/36, adr/37)
 */
const { initialValue, autofocus = false } = defineProps<{
  initialValue: string
  autofocus?: boolean
}>()

// 지금과 같은 검색어로 다시 제출하면 주소가 바뀌지 않는다. 그때 화면이 다시 조회하도록 알린다 (오류 뒤 다시 시도)
const emit = defineEmits<{ resubmit: [] }>()

const route = useRoute()
const router = useRouter()
const goBack = useGoBack('/')
const { add: addRecentSearch } = useRecentSearches()

const query = ref(initialValue)
const input = useTemplateRef<HTMLInputElement>('input')

watch(
  () => initialValue,
  (value) => {
    query.value = value
  },
)

onMounted(() => {
  if (autofocus) input.value?.focus()
})

function submit(): void {
  const q = query.value.trim()
  if (!q) return
  input.value?.blur()
  addRecentSearch(q)
  const next: LocationQuery = { ...route.query, q }
  delete next.sport
  delete next.favorite
  void router.push({ name: 'search', query: next }).then((failure) => {
    if (isNavigationFailure(failure, NavigationFailureType.duplicated)) emit('resubmit')
  })
}

function clear(): void {
  query.value = ''
  input.value?.focus()
}
</script>

<template>
  <div
    class="flex items-center gap-(--fp-space-8) bg-(--fp-bg-default) px-(--fp-space-16) py-(--fp-space-12)"
  >
    <button
      type="button"
      class="flex size-[44px] shrink-0 cursor-pointer items-center justify-center rounded-(--fp-radius-full) border border-(--fp-border-default) bg-(--fp-bg-default) text-(--fp-text-secondary) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
      aria-label="뒤로"
      @click="goBack"
    >
      <AppIcon name="back" :size="18" />
    </button>

    <form
      role="search"
      class="flex h-[48px] min-w-0 flex-1 items-center rounded-(--fp-radius-full) border border-(--fp-border-default) bg-(--fp-bg-default) pl-(--fp-space-20) text-(--fp-text-secondary) focus-within:border-(--fp-border-brand) focus-within:inset-ring focus-within:inset-ring-(--fp-border-brand)"
      :class="query ? 'pr-(--fp-space-8)' : 'pr-(--fp-space-20)'"
      @submit.prevent="submit"
    >
      <AppIcon name="search" :size="18" />
      <input
        ref="input"
        v-model="query"
        type="text"
        enterkeyhint="search"
        autocomplete="off"
        aria-label="검색어"
        placeholder="시설, 지역, 종목으로 찾기"
        class="type-body-m ml-(--fp-space-12) h-full min-w-0 flex-1 bg-transparent text-(--fp-text-primary) outline-none placeholder:text-(--fp-text-secondary)"
      />
      <button
        v-if="query"
        type="button"
        class="flex size-[44px] shrink-0 cursor-pointer items-center justify-center rounded-(--fp-radius-full) focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-(--fp-border-brand)"
        aria-label="검색어 지우기"
        @click="clear"
      >
        <AppIcon name="x" :size="18" />
      </button>
    </form>
  </div>
</template>
