<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute, useRouter, type LocationQueryRaw } from 'vue-router'

import { login } from '@/api/auth'
import { getDemoUsers } from '@/api/demo'
import { getServerTime } from '@/api/time'
import { ApiError } from '@/api/types'
import symbolUrl from '@/assets/fairplay-symbol.svg'
import wordmarkUrl from '@/assets/fairplay-wordmark.svg'
import AppButton from '@/components/common/AppButton.vue'
import AppInput from '@/components/common/AppInput.vue'
import { toSafeRedirect } from '@/router/redirect'
import { useAuthStore } from '@/stores/useAuthStore'
import { useToastStore } from '@/stores/useToastStore'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const toast = useToastStore()

const form = reactive({ email: '', password: '' })
const isSubmitting = ref(false)
/** 401 LOGIN_FAILED의 서버 문구. 칸에는 오류 상태를 주지 않고 폼 위 배너로만 보여 준다 (시안 AUTH-c) */
const failureMessage = ref<string | null>(null)
/** 시연 API는 demo profile에만 있어, 목록을 받았을 때만 진입 링크를 보여 준다 (adr/28-demo-entry-link-by-api.md) */
const isDemoAvailable = ref(false)

/** 가입 여부가 드러나지 않도록 형식·길이는 검사하지 않고 빈 칸만 본다. 최종 판단은 서버 */
const canSubmit = computed(() => form.email.trim() !== '' && form.password.trim() !== '')

/** 회원가입·시연 화면에도 돌아갈 곳을 넘긴다. 검사는 로그인에 성공한 화면이 toSafeRedirect로 한다 */
const redirectQuery = computed<LocationQueryRaw>(() => {
  const { redirect } = route.query
  return typeof redirect === 'string' ? { redirect } : {}
})

onMounted(async () => {
  try {
    const { items } = await getDemoUsers()
    isDemoAvailable.value = items.length > 0
  } catch (error) {
    // 404(demo profile 아님)를 포함해 실패하면 토스트 없이 링크만 숨긴다
    if (!(error instanceof ApiError)) throw error
  }
})

async function submit(): Promise<void> {
  if (!canSubmit.value || isSubmitting.value) return
  isSubmitting.value = true
  failureMessage.value = null
  try {
    // 공개 POST에도 CSRF 검사를 하므로 토큰 쿠키를 먼저 받는다 (로그아웃 뒤에는 쿠키가 없다)
    await getServerTime()
    const user = await login({ email: form.email, password: form.password })
    auth.markSignedIn(user)
    await router.replace(toSafeRedirect(router, route.query.redirect))
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    if (error.code === 'LOGIN_FAILED') failureMessage.value = error.message
    else if (error.code !== 'UNAUTHORIZED') toast.error(error.message)
  } finally {
    isSubmitting.value = false
  }
}
</script>

<template>
  <main class="flex flex-1 flex-col bg-(--fp-bg-default) px-(--fp-space-24)">
    <div class="pt-(--fp-space-32)">
      <h1 class="flex items-center gap-(--fp-space-8)">
        <img :src="symbolUrl" alt="" width="44" height="44" />
        <img :src="wordmarkUrl" alt="FairPlay" width="117" height="38" />
      </h1>
      <p class="type-body-s mt-(--fp-space-4) text-(--fp-text-secondary)">
        취소된 자리도 순서대로, 공정하게
      </p>
    </div>

    <form class="mt-(--fp-space-40)" novalidate @submit.prevent="submit">
      <p
        v-if="failureMessage"
        role="alert"
        class="type-body-s mb-(--fp-space-16) rounded-(--fp-radius-md) bg-(--fp-feedback-danger-subtle) px-(--fp-space-16) py-(--fp-space-12) break-keep text-(--fp-text-danger)"
      >
        {{ failureMessage }}
      </p>

      <div class="flex flex-col gap-(--fp-space-16)">
        <AppInput v-model="form.email" label="이메일" type="email" autocomplete="email" />
        <AppInput
          v-model="form.password"
          label="비밀번호"
          type="password"
          autocomplete="current-password"
        />
      </div>

      <AppButton
        class="mt-(--fp-space-16) w-full"
        type="submit"
        :disabled="!canSubmit"
        :loading="isSubmitting"
      >
        로그인
      </AppButton>
    </form>

    <RouterLink
      :to="{ name: 'signup', query: redirectQuery }"
      class="type-body-s-strong mt-(--fp-space-4) flex min-h-[44px] items-center justify-center self-center px-(--fp-space-12) text-(--fp-text-brand)"
    >
      계정이 없나요? 회원가입
    </RouterLink>

    <div class="mt-(--fp-space-4) flex items-center gap-(--fp-space-12)" aria-hidden="true">
      <span class="h-px flex-1 bg-(--fp-border-default)"></span>
      <span class="type-caption text-(--fp-text-secondary)">또는</span>
      <span class="h-px flex-1 bg-(--fp-border-default)"></span>
    </div>

    <!-- 소셜 로그인은 추후 기능이라 누를 수 없는 자리만 둔다 -->
    <div
      class="mt-(--fp-space-16) flex min-h-[52px] items-center justify-center gap-(--fp-space-8) rounded-(--fp-radius-md) border border-(--fp-border-strong) px-(--fp-space-16) break-keep"
    >
      <span class="type-body-s text-(--fp-text-tertiary)">소셜 로그인 (카카오 · 네이버)</span>
      <span
        class="type-label shrink-0 rounded-(--fp-radius-full) bg-(--fp-bg-muted) px-(--fp-space-8) py-(--fp-space-2) text-(--fp-text-secondary)"
      >
        추후
      </span>
    </div>

    <div
      v-if="isDemoAvailable"
      class="mt-auto flex flex-col items-center pt-(--fp-space-32) pb-(--fp-space-24) text-center break-keep"
    >
      <RouterLink
        :to="{ name: 'demo-users', query: redirectQuery }"
        class="type-caption-strong inline-flex min-h-[44px] items-center px-(--fp-space-12) text-(--fp-text-brand)"
      >
        시연 계정으로 바로 들어가기 ›
      </RouterLink>
      <p class="type-caption text-(--fp-text-secondary)">발표·사용성 테스트용</p>
    </div>
  </main>
</template>
