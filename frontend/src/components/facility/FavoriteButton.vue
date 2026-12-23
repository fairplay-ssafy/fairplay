<script setup lang="ts">
import { ref } from 'vue'

import { addFavorite, removeFavorite } from '@/api/favorite'
import { ApiError } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'
import { useToastStore } from '@/stores/useToastStore'

/**
 * 시설 상세 헤더의 즐겨찾기 ☆. 서버가 204를 준 뒤에만 change로 새 상태를 알린다.
 * requireSignIn: 비로그인이면 로그인 화면으로 보내고 false를 돌려준다.
 * 시설이 바뀌면 쓰는 쪽이 :key로 새로 만든다 (요청 중 상태가 다음 시설에 남지 않게)
 */
const { facilityId, favorite, requireSignIn } = defineProps<{
  facilityId: number
  favorite: boolean
  requireSignIn: () => boolean
}>()

const emit = defineEmits<{ change: [favorite: boolean] }>()

const toast = useToastStore()
const isPending = ref(false)

async function toggle(): Promise<void> {
  if (isPending.value || !requireSignIn()) return
  isPending.value = true
  const next = !favorite
  try {
    await (next ? addFavorite(facilityId) : removeFavorite(facilityId))
    emit('change', next)
  } catch (reason) {
    // 401은 로그인 화면으로 이동하므로 토스트를 띄우지 않는다
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    toast.error(reason instanceof Error ? reason.message : String(reason))
  } finally {
    isPending.value = false
  }
}
</script>

<template>
  <!-- 요청 중에 disabled를 걸면 키보드 포커스가 사라져서 aria-disabled로 알리고 toggle에서 막는다 -->
  <button
    type="button"
    class="flex size-[44px] shrink-0 cursor-pointer items-center justify-center rounded-(--fp-radius-md) focus-visible:outline-2 focus-visible:outline-(--fp-border-brand) aria-disabled:cursor-default"
    :class="favorite ? 'text-(--fp-brand-primary)' : 'text-(--fp-text-secondary)'"
    aria-label="즐겨찾기"
    :aria-pressed="favorite"
    :aria-disabled="isPending || undefined"
    :aria-busy="isPending || undefined"
    @click="toggle"
  >
    <AppIcon name="star" :size="22" :filled="favorite" />
  </button>
</template>
