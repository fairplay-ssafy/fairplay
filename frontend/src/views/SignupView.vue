<script setup lang="ts">
import { computed, reactive, ref, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { signup } from '@/api/auth'
import { getServerTime } from '@/api/time'
import { ApiError, type FieldError, type InvalidInputData } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import AppInput from '@/components/common/AppInput.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import { toSafeRedirect } from '@/router/redirect'
import { useAuthStore } from '@/stores/useAuthStore'
import { useToastStore } from '@/stores/useToastStore'

/*
 * 사전 검사는 서버(SignupRequest·AuthController)와 같은 조건으로 버튼만 끈다.
 * 칸 아래에는 서버 문구와 시안에 있는 문구만 쓴다 (adr/29-signup-client-validation.md)
 */
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+$/ // 서버 @Email보다 느슨하게 둔다. 최종 판단은 서버
const PASSWORD_PATTERN = /^(?=[\s\S]*[A-Za-z])(?=[\s\S]*[0-9])[\s\S]{8,}$/
const MAX_EMAIL_LENGTH = 255
const MAX_PASSWORD_BYTES = 72
const MAX_NAME_LENGTH = 50
/** 명세 1번과 시안 AUTH-d의 문구. 서버 문구와 같다 */
const PASSWORD_MISMATCH = '비밀번호가 서로 달라요'

type FieldName = 'email' | 'password' | 'passwordConfirm' | 'name' | 'termsAgreed'
const FIELD_NAMES: readonly FieldName[] = [
  'email',
  'password',
  'passwordConfirm',
  'name',
  'termsAgreed',
]

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const toast = useToastStore()

const form = reactive({
  email: '',
  password: '',
  passwordConfirm: '',
  name: '',
  termsAgreed: false,
  notifyOptIn: false,
})
const serverErrors = ref<Partial<Record<FieldName, string>>>({})
const isSubmitting = ref(false)
/** 입력 중에 바로 빨갛게 바뀌지 않도록, 칸을 한 번 떠난 뒤부터 규칙 위반을 보여 준다 */
const isPasswordTouched = ref(false)
const isPasswordConfirmTouched = ref(false)

const inputs = {
  email: useTemplateRef<InstanceType<typeof AppInput>>('email'),
  password: useTemplateRef<InstanceType<typeof AppInput>>('password'),
  passwordConfirm: useTemplateRef<InstanceType<typeof AppInput>>('passwordConfirm'),
  name: useTemplateRef<InstanceType<typeof AppInput>>('name'),
}
const termsCheckbox = useTemplateRef<HTMLInputElement>('terms')

const isBlank = (value: string) => value.trim() === ''

const isEmailValid = computed(
  () =>
    !isBlank(form.email) && form.email.length <= MAX_EMAIL_LENGTH && EMAIL_PATTERN.test(form.email),
)
const isPasswordRuleValid = computed(
  () => !isBlank(form.password) && PASSWORD_PATTERN.test(form.password),
)
const isPasswordValid = computed(
  () =>
    isPasswordRuleValid.value &&
    new TextEncoder().encode(form.password).length <= MAX_PASSWORD_BYTES,
)
const isPasswordConfirmMatched = computed(
  () => !isBlank(form.passwordConfirm) && form.passwordConfirm === form.password,
)
const isNameValid = computed(() => !isBlank(form.name) && form.name.length <= MAX_NAME_LENGTH)

const canSubmit = computed(
  () =>
    isEmailValid.value &&
    isPasswordValid.value &&
    isPasswordConfirmMatched.value &&
    isNameValid.value &&
    form.termsAgreed,
)

const showsPasswordRuleViolation = computed(
  () => form.password !== '' && !isPasswordRuleValid.value && isPasswordTouched.value,
)
const passwordConfirmError = computed(() => {
  if (serverErrors.value.passwordConfirm) return serverErrors.value.passwordConfirm
  const isTyped = form.passwordConfirm !== ''
  // 칸을 떠났거나 비밀번호 길이만큼 입력했으면 다른지 알려 준다
  const isDone =
    isPasswordConfirmTouched.value || form.passwordConfirm.length >= form.password.length
  return isTyped && isDone && form.passwordConfirm !== form.password ? PASSWORD_MISMATCH : null
})

// 칸을 고치면 그 칸의 서버 오류를 지운다. 비밀번호가 바뀌면 확인 칸의 서버 오류도 맞지 않는다
watch(
  () => form.email,
  () => clearServerError('email'),
)
watch(
  () => form.password,
  () => {
    clearServerError('password')
    clearServerError('passwordConfirm')
  },
)
watch(
  () => form.passwordConfirm,
  () => clearServerError('passwordConfirm'),
)
watch(
  () => form.name,
  () => clearServerError('name'),
)
watch(
  () => form.termsAgreed,
  () => clearServerError('termsAgreed'),
)

function clearServerError(field: FieldName): void {
  if (!serverErrors.value[field]) return
  const next = { ...serverErrors.value }
  delete next[field]
  serverErrors.value = next
}

function isFieldName(field: string): field is FieldName {
  return (FIELD_NAMES as readonly string[]).includes(field)
}

function isFieldError(value: unknown): value is FieldError {
  if (typeof value !== 'object' || value === null) return false
  const { field, message } = value as Record<string, unknown>
  return typeof field === 'string' && typeof message === 'string'
}

function readFieldErrors(data: unknown): FieldError[] {
  if (typeof data !== 'object' || data === null) return []
  const { fields } = data as Partial<Record<keyof InvalidInputData, unknown>>
  return Array.isArray(fields) ? fields.filter(isFieldError) : []
}

function focusField(field: FieldName): void {
  if (field === 'termsAgreed') termsCheckbox.value?.focus()
  else inputs[field].value?.focus()
}

function showInvalidInput(error: ApiError): void {
  const next: Partial<Record<FieldName, string>> = {}
  const unknownMessages: string[] = []
  for (const { field, message } of readFieldErrors(error.data)) {
    if (isFieldName(field)) next[field] ??= message
    else unknownMessages.push(message)
  }
  serverErrors.value = next

  const firstField = FIELD_NAMES.find((field) => next[field])
  if (firstField) focusField(firstField)
  // 칸에 붙일 수 없는 오류(알 수 없는 field, fields 없음)는 토스트로 알린다
  if (unknownMessages.length > 0) toast.error(unknownMessages[0]!)
  else if (!firstField) toast.error(error.message)
}

async function submit(): Promise<void> {
  if (!canSubmit.value || isSubmitting.value) return
  isSubmitting.value = true
  try {
    // 공개 POST에도 CSRF 검사를 하므로 토큰 쿠키를 먼저 받는다 (로그아웃 뒤에는 쿠키가 없다)
    await getServerTime()
    const user = await signup({ ...form })
    auth.markSignedIn(user)
    await router.replace(toSafeRedirect(router, route.query.redirect))
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    if (error.code === 'INVALID_INPUT') showInvalidInput(error)
    else if (error.code === 'EMAIL_DUPLICATE') {
      serverErrors.value = { email: error.message }
      focusField('email')
    } else if (error.code !== 'UNAUTHORIZED') toast.error(error.message)
  } finally {
    isSubmitting.value = false
  }
}
</script>

<template>
  <NavHeader title="회원가입" fallback="/login" />
  <main class="flex flex-1 flex-col bg-(--fp-bg-default)">
    <form class="flex flex-1 flex-col" novalidate @submit.prevent="submit">
      <div class="px-(--fp-space-24) pt-(--fp-space-24)">
        <h2 class="type-title-m text-(--fp-text-primary)">계정을 만들어요</h2>
        <p class="type-body-s mt-(--fp-space-4) text-(--fp-text-secondary)">
          가입하면 바로 예약하고 대기할 수 있어요
        </p>

        <div class="mt-(--fp-space-16) flex flex-col gap-(--fp-space-16)">
          <AppInput
            ref="email"
            v-model="form.email"
            label="이메일"
            type="email"
            autocomplete="email"
            :error="serverErrors.email"
          />
          <AppInput
            ref="password"
            v-model="form.password"
            label="비밀번호"
            type="password"
            autocomplete="new-password"
            hint="8자 이상, 영문과 숫자를 섞어 주세요"
            :hint-tone="showsPasswordRuleViolation ? 'danger' : 'default'"
            :error="serverErrors.password"
            @focusout="isPasswordTouched = true"
          />
          <AppInput
            ref="passwordConfirm"
            v-model="form.passwordConfirm"
            label="비밀번호 확인"
            type="password"
            autocomplete="new-password"
            :error="passwordConfirmError"
            @focusout="isPasswordConfirmTouched = true"
          />
          <AppInput
            ref="name"
            v-model="form.name"
            label="이름"
            autocomplete="name"
            hint="예약 확정 화면에 표시돼요"
            :error="serverErrors.name"
          />
        </div>

        <div class="mt-(--fp-space-16) flex flex-col gap-(--fp-space-8)">
          <div>
            <label class="checkbox-row">
              <input
                ref="terms"
                v-model="form.termsAgreed"
                type="checkbox"
                class="peer sr-only"
                :aria-invalid="Boolean(serverErrors.termsAgreed) || undefined"
                :aria-describedby="serverErrors.termsAgreed ? 'signup-terms-error' : undefined"
              />
              <span class="checkbox-box" aria-hidden="true"></span>
              <span class="type-body-s text-(--fp-text-primary)">
                [필수] 이용약관과 개인정보 수집에 동의해요
              </span>
            </label>
            <p
              v-if="serverErrors.termsAgreed"
              id="signup-terms-error"
              class="type-caption-strong mt-(--fp-space-8) break-keep text-(--fp-text-danger)"
            >
              {{ serverErrors.termsAgreed }}
            </p>
          </div>
          <label class="checkbox-row">
            <input v-model="form.notifyOptIn" type="checkbox" class="peer sr-only" />
            <span class="checkbox-box" aria-hidden="true"></span>
            <span class="type-body-s text-(--fp-text-primary)">
              [선택] 빈자리·승계 알림을 받을게요
            </span>
          </label>
        </div>
      </div>

      <div class="mt-auto px-(--fp-space-24) pt-(--fp-space-32) pb-(--fp-space-24)">
        <AppButton class="w-full" type="submit" :disabled="!canSubmit" :loading="isSubmitting">
          가입하기
        </AppButton>
      </div>
    </form>
  </main>
</template>

<style scoped>
.checkbox-row {
  display: flex;
  align-items: flex-start;
  gap: var(--fp-space-8);
  cursor: pointer;
  word-break: keep-all;
}

/* 시안: 체크하면 brand 바탕에 흰 네모 표시. 체크 전은 테두리만 */
.checkbox-box {
  position: relative;
  flex-shrink: 0;
  width: 20px;
  height: 20px;
  border: 1px solid var(--fp-border-strong);
  border-radius: var(--fp-radius-sm);
  background: var(--fp-bg-default);
}

.peer:checked + .checkbox-box {
  border-color: var(--fp-brand-primary);
  background: var(--fp-brand-primary);
}

.peer:checked + .checkbox-box::after {
  content: '';
  position: absolute;
  inset: var(--fp-space-4);
  /* 시안은 2px인데 맞는 토큰이 없다. 6px 토큰은 10px 표시를 동그라미로 만들어, 2px에 더 가까운 직각으로 둔다 */
  border-radius: 0;
  background: var(--fp-bg-default);
}

.peer:focus-visible + .checkbox-box {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
