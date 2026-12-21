<script setup lang="ts">
import { useRouter } from 'vue-router'

import { useAuthStore } from '@/stores/useAuthStore'
import AppIcon from './AppIcon.vue'

/** fallback: 앱 안에 이전 화면이 없을 때(딥링크로 바로 들어옴) 뒤로 버튼이 갈 경로 */
const { title, fallback = '/' } = defineProps<{ title: string; fallback?: string }>()

const router = useRouter()
const auth = useAuthStore()

function goBack(): void {
  // vue-router가 history.state.back에 앱 안의 이전 경로를 적어 둔다
  const back: unknown = window.history.state?.back
  // 로그인한 뒤 로그인·회원가입 화면으로 돌아가면 가드가 이 화면으로 다시 보내 빠져나갈 수 없다
  const isBlocked =
    typeof back === 'string' &&
    auth.status === 'signedIn' &&
    router.resolve(back).meta.access === 'guest'

  if (back && !isBlocked) router.back()
  else void router.replace(fallback)
}
</script>

<template>
  <header class="flex h-[56px] shrink-0 items-center bg-(--fp-bg-default) pr-(--fp-space-20)">
    <button
      type="button"
      class="flex h-full w-[40px] shrink-0 cursor-pointer items-center pl-[10px] text-(--fp-text-secondary)"
      aria-label="뒤로"
      @click="goBack"
    >
      <AppIcon name="back" :size="22" />
    </button>
    <h1 v-if="title" class="type-title-s min-w-0 truncate text-(--fp-text-primary)">{{ title }}</h1>
    <div v-if="$slots.right" class="ml-auto flex shrink-0 items-center pl-(--fp-space-12)">
      <slot name="right" />
    </div>
  </header>
</template>
