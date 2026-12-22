<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { demoLogin, getDemoUsers } from '@/api/demo'
import { getServerTime } from '@/api/time'
import { ApiError, type DemoUser } from '@/api/types'
import NavHeader from '@/components/common/NavHeader.vue'
import { toSafeRedirect } from '@/router/redirect'
import { useAuthStore } from '@/stores/useAuthStore'
import { useToastStore } from '@/stores/useToastStore'
import { toDisplayName } from '@/utils/format'

/*
 * 시연 계정 선택 (시안 103:2037). 시연 API는 demo profile에만 있어 아니면 404다.
 * 로그인 화면 링크 말고도 #30·예약 화면의 계정 전환에서 들어오므로 public 화면이다
 */
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const toast = useToastStore()

const users = ref<DemoUser[] | null>(null)
const loadError = ref<ApiError | null>(null)
/** 시연 로그인 중인 사용자. 그동안 모든 카드를 누를 수 없다 */
const pendingUserId = ref<number | null>(null)

onMounted(async () => {
  try {
    users.value = (await getDemoUsers()).items
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    loadError.value = error
  }
})

/** 이름 배지: 부르는 이름(김민수 → 민수)의 첫 글자 */
function badgeOf(name: string): string {
  return Array.from(toDisplayName(name))[0] ?? ''
}

async function select(user: DemoUser): Promise<void> {
  if (pendingUserId.value !== null) return
  pendingUserId.value = user.userId
  try {
    // 공개 POST에도 CSRF 검사를 하므로 토큰 쿠키를 먼저 받는다
    await getServerTime()
    const signedIn = await demoLogin(user.userId)
    auth.markSignedIn(signedIn)
    await router.replace(toSafeRedirect(router, route.query.redirect))
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    if (error.code !== 'UNAUTHORIZED') toast.error(error.message)
  } finally {
    pendingUserId.value = null
  }
}
</script>

<template>
  <NavHeader title="" fallback="/login" />
  <main class="flex flex-1 flex-col bg-(--fp-bg-subtle) px-(--fp-space-20) pt-(--fp-space-24)">
    <h1 class="type-title-m text-(--fp-text-primary)">누구로 시작할까요?</h1>
    <p class="type-caption mt-(--fp-space-12) text-(--fp-text-secondary)">
      시연용 계정을 선택해 바로 들어갈 수 있어요.
    </p>

    <div v-if="loadError" class="flex flex-1 items-center justify-center py-(--fp-space-40)">
      <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
        {{ loadError.message }}
      </p>
    </div>

    <div v-else-if="!users" class="flex justify-center py-(--fp-space-40)" aria-busy="true">
      <span
        class="size-[20px] animate-spin rounded-(--fp-radius-full) border-2 border-(--fp-border-brand) border-t-transparent motion-reduce:animate-none"
      ></span>
      <span class="sr-only">불러오는 중</span>
    </div>

    <p
      v-else-if="users.length === 0"
      class="type-body-s py-(--fp-space-40) text-center break-keep text-(--fp-text-primary)"
    >
      시연 계정이 없어요
    </p>

    <ul v-else class="mt-(--fp-space-24) flex flex-col gap-(--fp-space-12) pb-(--fp-space-24)">
      <li v-for="user in users" :key="user.userId">
        <!-- 요청 중에 disabled를 걸면 포커스가 사라져 aria-disabled로 알리고 select에서 막는다 -->
        <button
          type="button"
          class="demo-card"
          :aria-disabled="pendingUserId !== null || undefined"
          :aria-busy="pendingUserId === user.userId || undefined"
          @click="select(user)"
        >
          <span
            class="type-label flex h-[24px] w-[28px] shrink-0 items-center justify-center rounded-(--fp-radius-full) bg-(--fp-brand-subtle) text-(--fp-text-brand)"
            aria-hidden="true"
          >
            {{ badgeOf(user.name) }}
          </span>
          <span class="flex min-w-0 flex-1 flex-col text-left">
            <span class="type-body-l-strong truncate text-(--fp-text-primary)">{{
              user.name
            }}</span>
            <span class="type-caption truncate text-(--fp-text-secondary)">{{ user.email }}</span>
          </span>
          <span
            v-if="pendingUserId === user.userId"
            class="size-[16px] shrink-0 animate-spin rounded-(--fp-radius-full) border-2 border-(--fp-text-secondary) border-t-transparent motion-reduce:animate-none"
            aria-hidden="true"
          ></span>
          <span v-else class="type-body-l shrink-0 text-(--fp-text-secondary)" aria-hidden="true">
            ›
          </span>
        </button>
      </li>
    </ul>
  </main>
</template>

<style scoped>
.demo-card {
  display: flex;
  align-items: center;
  gap: var(--fp-space-16);
  width: 100%;
  min-height: 68px;
  padding: var(--fp-space-12) var(--fp-space-16);
  border: 1px solid var(--fp-border-default);
  border-radius: var(--fp-radius-lg);
  background: var(--fp-bg-default);
  cursor: pointer;
}

.demo-card[aria-disabled='true'] {
  cursor: default;
}

.demo-card:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
