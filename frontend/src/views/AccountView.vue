<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { logout } from '@/api/auth'
import { getMe, updateMe } from '@/api/me'
import { ApiError, type MeResponse } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'
import ConfirmModal from '@/components/common/ConfirmModal.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import { useAuthStore } from '@/stores/useAuthStore'
import { useToastStore } from '@/stores/useToastStore'
import { toDisplayName } from '@/utils/format'

/*
 * 내 정보 (시안 ACCOUNT-a 103:3459, 로그아웃 확인 ACCOUNT-b 103:3490).
 * 알림 수신 동의는 서버 응답을 받은 뒤에 바꿔 그린다 (낙관적으로 먼저 바꾸지 않는다)
 */
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const toast = useToastStore()

const me = ref<MeResponse | null>(null)
const loadError = ref<ApiError | null>(null)
/** 알림 설정 변경 요청 중. 그동안 토글을 다시 누를 수 없다 */
const savingNotify = ref(false)
const logoutOpen = ref(false)
const loggingOut = ref(false)

onMounted(async () => {
  try {
    me.value = await getMe()
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    // getMe는 401이어도 로그인 화면으로 보내지 않으므로 여기서 보낸다. 토스트는 띄우지 않는다
    if (error.code === 'UNAUTHORIZED') {
      auth.markSignedOut()
      await router.replace({ name: 'login', query: { redirect: route.fullPath } })
      return
    }
    loadError.value = error
  }
})

/** 프로필 배지: 부르는 이름(김민수 → 민수)의 첫 글자 */
function badgeOf(name: string): string {
  return Array.from(toDisplayName(name))[0] ?? ''
}

async function toggleNotify(): Promise<void> {
  if (!me.value || savingNotify.value) return
  savingNotify.value = true
  try {
    me.value = await updateMe({ notifyOptIn: !me.value.notifyOptIn })
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    // 401은 로그인 화면으로 이동하므로 토스트를 띄우지 않는다
    if (error.code !== 'UNAUTHORIZED') toast.error(error.message)
  } finally {
    savingNotify.value = false
  }
}

async function confirmLogout(): Promise<void> {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await logout()
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    // 401은 이미 세션이 없다는 뜻이라 로그아웃된 것으로 본다. 그 밖의 실패는 모달을 열어 둔다
    if (error.code !== 'UNAUTHORIZED') {
      toast.error(error.message)
      loggingOut.value = false
      return
    }
  }
  logoutOpen.value = false
  loggingOut.value = false
  auth.markSignedOut()
  await router.replace({ name: 'home' })
}
</script>

<template>
  <NavHeader title="내 정보" />
  <main class="flex flex-1 flex-col bg-(--fp-bg-subtle) p-(--fp-space-20)">
    <div v-if="loadError" class="flex flex-1 items-center justify-center py-(--fp-space-40)">
      <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
        {{ loadError.message }}
      </p>
    </div>

    <div v-else-if="!me" class="flex justify-center py-(--fp-space-40)" aria-busy="true">
      <span
        class="size-[20px] animate-spin rounded-(--fp-radius-full) border-2 border-(--fp-border-brand) border-t-transparent motion-reduce:animate-none"
      ></span>
      <span class="sr-only">불러오는 중</span>
    </div>

    <template v-else>
      <section
        class="flex items-center gap-(--fp-space-12) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) p-(--fp-space-16)"
        aria-label="프로필"
      >
        <span
          class="type-body-l-strong flex size-[48px] shrink-0 items-center justify-center rounded-(--fp-radius-full) bg-(--fp-brand-subtle) text-(--fp-text-brand)"
          aria-hidden="true"
        >
          {{ badgeOf(me.name) }}
        </span>
        <div class="flex min-w-0 flex-1 flex-col gap-(--fp-space-4)">
          <p class="type-body-l-strong truncate text-(--fp-text-primary)">{{ me.name }}</p>
          <p class="type-caption truncate text-(--fp-text-secondary)">{{ me.email }}</p>
        </div>
      </section>

      <ul
        class="mt-(--fp-space-16) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16)"
        aria-label="설정"
      >
        <li>
          <!-- 요청 중에 disabled를 걸면 포커스가 사라져 aria-disabled로 알리고 toggleNotify에서 막는다 -->
          <button
            type="button"
            role="switch"
            class="settings-row cursor-pointer"
            :aria-checked="me.notifyOptIn"
            :aria-disabled="savingNotify || undefined"
            :aria-busy="savingNotify || undefined"
            @click="toggleNotify"
          >
            <span class="type-body-s flex-1 text-left text-(--fp-text-primary)">알림 설정</span>
            <span class="switch-track" :data-on="me.notifyOptIn" aria-hidden="true">
              <span class="switch-thumb"></span>
            </span>
          </button>
        </li>
        <li class="border-t border-(--fp-border-default)">
          <!-- 약관 화면이 아직 없어 누를 수 없는 줄로 둔다 (#30 계획 답 1) -->
          <div class="settings-row">
            <span class="type-body-s flex-1 text-(--fp-text-primary)">
              이용약관 · 개인정보 처리방침
            </span>
          </div>
        </li>
        <li class="border-t border-(--fp-border-default)">
          <button type="button" class="settings-row cursor-pointer" @click="logoutOpen = true">
            <span class="type-body-s flex-1 text-left text-(--fp-text-primary)">로그아웃</span>
            <span class="text-(--fp-text-secondary)">
              <AppIcon name="chevron" :size="22" />
            </span>
          </button>
        </li>
      </ul>

      <section
        v-if="me.isDemo"
        class="mt-(--fp-space-16) rounded-(--fp-radius-lg) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) pt-(--fp-space-16) pb-(--fp-space-8)"
        aria-labelledby="account-switch-title"
      >
        <div class="flex items-center gap-(--fp-space-8)">
          <h2 id="account-switch-title" class="type-body-l-strong text-(--fp-text-primary)">
            사용자 전환
          </h2>
          <span
            class="type-label rounded-(--fp-radius-full) bg-(--fp-brand-subtle) px-(--fp-space-8) py-(--fp-space-4) text-(--fp-text-brand)"
          >
            시연용
          </span>
        </div>
        <p class="type-caption mt-(--fp-space-8) break-keep text-(--fp-text-secondary)">
          민수와 지은을 비밀번호 없이 전환해 시연해요.
        </p>
        <RouterLink
          to="/demo"
          class="type-body-s-strong inline-flex min-h-[44px] items-center text-(--fp-text-brand)"
        >
          시연 계정 목록 열기 <span aria-hidden="true">›</span>
        </RouterLink>
      </section>

      <p class="type-caption mt-auto pt-(--fp-space-40) text-(--fp-text-secondary)">
        FairPlay v0.1
      </p>
    </template>
  </main>

  <ConfirmModal
    v-model:open="logoutOpen"
    title="로그아웃할까요?"
    :description="'결제 대기 중인 예약과 대기 순번은\n그대로 유지돼요.'"
    confirm-label="로그아웃"
    cancel-label="취소"
    :loading="loggingOut"
    @confirm="confirmLogout"
  />
</template>

<style scoped>
.settings-row {
  display: flex;
  align-items: center;
  gap: var(--fp-space-12);
  width: 100%;
  min-height: 56px;
}

.settings-row[aria-disabled='true'] {
  cursor: default;
}

.settings-row:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.switch-track {
  position: relative;
  flex-shrink: 0;
  width: 44px;
  height: 24px;
  border-radius: var(--fp-radius-full);
  background: var(--fp-text-secondary);
  transition: background-color 150ms;
}

.switch-track[data-on='true'] {
  background: var(--fp-brand-primary);
}

.switch-thumb {
  position: absolute;
  top: 3px;
  left: 3px;
  width: 18px;
  height: 18px;
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
  transition: transform 150ms;
}

.switch-track[data-on='true'] .switch-thumb {
  transform: translateX(20px);
}

@media (prefers-reduced-motion: reduce) {
  .switch-track,
  .switch-thumb {
    transition: none;
  }
}
</style>
