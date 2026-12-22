<script setup lang="ts">
import { computed, useId, useTemplateRef } from 'vue'

/**
 * 라벨 + 입력 칸 + 아래 문구 (Figma Input).
 * error가 있으면 도움말 대신 오류를 보여 준다. 오류 문구는 서버 message 그대로 넘긴다.
 * hintTone 'danger': 오류 문구 없이 도움말만 오류 색으로 바꾼다 (규칙을 어겼을 때. adr/29)
 */
const {
  label,
  type = 'text',
  autocomplete,
  hint,
  error,
  hintTone = 'default',
} = defineProps<{
  label: string
  type?: 'text' | 'email' | 'password'
  autocomplete?: string
  hint?: string
  error?: string | null
  hintTone?: 'default' | 'danger'
}>()

const model = defineModel<string>({ required: true })

const id = useId()
const messageId = `${id}-message`
const input = useTemplateRef<HTMLInputElement>('input')

const message = computed(() => error || hint || '')
const isInvalid = computed(() => Boolean(error) || (Boolean(hint) && hintTone === 'danger'))

defineExpose({ focus: () => input.value?.focus() })
</script>

<template>
  <div class="flex flex-col">
    <label :for="id" class="type-caption-strong text-(--fp-text-primary)">{{ label }}</label>
    <input
      :id="id"
      ref="input"
      v-model="model"
      :type="type"
      :autocomplete="autocomplete"
      :aria-invalid="isInvalid || undefined"
      :aria-describedby="message ? messageId : undefined"
      class="type-body-m mt-(--fp-space-8) h-[48px] w-full rounded-(--fp-radius-md) border bg-(--fp-bg-default) px-(--fp-space-16) text-(--fp-text-primary) outline-none"
      :class="
        isInvalid
          ? 'border-(--fp-text-danger) focus:inset-ring focus:inset-ring-(--fp-text-danger)'
          : 'border-(--fp-border-strong) focus:border-(--fp-border-brand) focus:inset-ring focus:inset-ring-(--fp-border-brand)'
      "
    />
    <p
      v-if="error"
      :id="messageId"
      class="type-caption-strong mt-(--fp-space-8) break-keep text-(--fp-text-danger)"
    >
      {{ error }}
    </p>
    <p
      v-else-if="hint"
      :id="messageId"
      class="type-caption mt-(--fp-space-4) break-keep"
      :class="hintTone === 'danger' ? 'text-(--fp-text-danger)' : 'text-(--fp-text-secondary)'"
    >
      {{ hint }}
    </p>
  </div>
</template>
