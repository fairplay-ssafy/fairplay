<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { useRoute } from 'vue-router'

import { askFacilityRule, getFacility } from '@/api/facility'
import { ApiError, type FacilityDetailResponse, type RuleAnswerResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import AppIcon from '@/components/common/AppIcon.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import { useToastStore } from '@/stores/useToastStore'

/** 이용 규정 물어보기 (Figma Design AI a·b). 질문과 답은 저장하지 않고 화면 안에서만 쌓는다 */
const route = useRoute()
const toast = useToastStore()

const EXAMPLE_QUESTIONS = ['비 오면 환불돼요?', '취소는 언제까지?', '노쇼하면 어떻게 돼요?']
/** docs/api-spec.md: question은 앞뒤 공백을 뺀 1~200자 */
const QUESTION_MAX_LENGTH = 200

interface Exchange {
  id: number
  question: string
  /** 응답을 기다리는 동안 null */
  response: RuleAnswerResponse | null
}

const facilityId = computed(() => Number(route.params.facilityId))

const facility = shallowRef<FacilityDetailResponse | null>(null)
const facilityError = shallowRef<Error | null>(null)
const exchanges = ref<Exchange[]>([])
const draft = ref('')
const isAsking = ref(false)
const list = useTemplateRef<HTMLOListElement>('list')

let lastId = 0
/** 시설이 바뀌거나 화면을 벗어나면 늘린다. 그 전에 보낸 요청의 결과는 버린다 */
let generation = 0

async function loadFacility(id: number): Promise<void> {
  const current = ++generation
  facility.value = null
  facilityError.value = null
  exchanges.value = []
  draft.value = ''
  isAsking.value = false
  try {
    const result = await getFacility(id)
    if (current === generation) facility.value = result
  } catch (reason) {
    if (current !== generation) return
    facilityError.value = reason instanceof Error ? reason : new Error(String(reason))
  }
}

watch(
  () => route.params.facilityId,
  () => {
    if (route.name === 'facility-rules') void loadFacility(facilityId.value)
  },
  { immediate: true },
)

onUnmounted(() => {
  generation += 1
})

/** 긴 답은 처음부터 읽도록 마지막 질문을 화면 위에 맞춘다 */
async function scrollToLatest(): Promise<void> {
  await nextTick()
  list.value?.lastElementChild?.scrollIntoView({ block: 'start' })
}

async function ask(text: string): Promise<void> {
  const question = text.trim()
  if (!question || isAsking.value) return

  const current = generation
  const id = ++lastId
  isAsking.value = true
  exchanges.value.push({ id, question, response: null })
  void scrollToLatest()

  try {
    const response = await askFacilityRule(facilityId.value, question)
    if (current !== generation) return
    const exchange = exchanges.value.find((item) => item.id === id)
    if (exchange) exchange.response = response
    void scrollToLatest()
  } catch (reason) {
    if (current !== generation) return
    exchanges.value = exchanges.value.filter((item) => item.id !== id)
    // 다시 보낼 수 있게 남긴다. 칩을 누른 경우 쓰던 글이 있으면 덮지 않는다
    if (!draft.value.trim()) draft.value = question
    // 401은 로그인 화면으로 이동하므로 토스트를 띄우지 않는다
    if (reason instanceof ApiError && reason.code !== 'UNAUTHORIZED') toast.error(reason.message)
  } finally {
    if (current === generation) isAsking.value = false
  }
}

/** 입력 칸의 글을 보낸다. 입력 칸은 비우고, 실패하면 ask가 되돌린다 */
function submit(): void {
  const question = draft.value.trim()
  if (!question || isAsking.value) return
  draft.value = ''
  void ask(question)
}

// v-model은 조합이 끝나야 값을 바꾸는 입력기가 있어, 글자를 치는 즉시 버튼이 켜지도록 직접 받는다
function onInput(event: Event): void {
  if (event.target instanceof HTMLInputElement) draft.value = event.target.value
}

function callOffice(phone: string): void {
  window.location.href = `tel:${phone}`
}
</script>

<template>
  <NavHeader title="이용 규정 물어보기" :fallback="`/facilities/${facilityId}`" />

  <main v-if="facilityError" class="flex flex-1 items-center justify-center p-(--fp-space-20)">
    <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
      {{ facilityError.message }}
    </p>
  </main>

  <template v-else-if="facility">
    <main class="flex flex-1 flex-col px-(--fp-space-20) py-(--fp-space-16)">
      <p class="type-caption wrap-anywhere break-keep text-(--fp-text-secondary)">
        {{ facility.name }} 운영 규정 기준
      </p>

      <ul aria-label="자주 묻는 질문" class="mt-(--fp-space-8) flex flex-wrap gap-x-(--fp-space-8)">
        <li v-for="example in EXAMPLE_QUESTIONS" :key="example">
          <button
            type="button"
            class="chip-target flex min-h-[44px] cursor-pointer items-center disabled:cursor-default"
            :disabled="isAsking"
            @click="ask(example)"
          >
            <span class="chip type-body-s-strong">{{ example }}</span>
          </button>
        </li>
      </ul>

      <ol
        ref="list"
        role="log"
        :aria-busy="isAsking"
        class="mt-(--fp-space-16) flex flex-col gap-(--fp-space-24)"
      >
        <li v-for="exchange in exchanges" :key="exchange.id" class="flex flex-col">
          <p
            class="type-body-m max-w-[85%] self-end rounded-(--fp-radius-lg) bg-(--fp-brand-subtle) px-(--fp-space-16) py-(--fp-space-12) wrap-anywhere break-keep whitespace-pre-wrap text-(--fp-brand-on-subtle)"
          >
            {{ exchange.question }}
          </p>

          <div class="card mt-(--fp-space-12)">
            <template v-if="!exchange.response">
              <span
                class="block size-[20px] animate-spin rounded-(--fp-radius-full) border-2 border-(--fp-brand-primary) border-t-transparent motion-reduce:animate-none"
                aria-hidden="true"
              />
              <span class="sr-only">답변을 기다리는 중</span>
            </template>

            <template v-else-if="exchange.response.answered">
              <p class="type-body-m source-text text-(--fp-text-primary)">
                {{ exchange.response.answer }}
              </p>
              <div
                class="mt-(--fp-space-12) rounded-(--fp-radius-md) bg-(--fp-brand-subtle) p-(--fp-space-12)"
              >
                <p class="type-label text-(--fp-brand-on-subtle)">근거</p>
                <ul class="flex flex-col gap-(--fp-space-12)">
                  <li
                    v-for="(source, index) in exchange.response.sources"
                    :key="index"
                    class="mt-(--fp-space-8)"
                  >
                    <p
                      class="type-caption-strong wrap-anywhere break-keep text-(--fp-brand-on-subtle)"
                    >
                      {{ source.title }}
                    </p>
                    <blockquote
                      class="type-caption source-text mt-(--fp-space-4) text-(--fp-brand-on-subtle)"
                    >
                      {{ source.excerpt }}
                    </blockquote>
                  </li>
                </ul>
              </div>
            </template>

            <template v-else>
              <p class="type-body-m break-keep text-(--fp-text-primary)">
                이 시설의 규정 문서에서 관련 내용을 찾지 못했어요. 관리사무소에 직접 확인해 주세요.
              </p>
              <AppButton
                v-if="exchange.response.phone"
                variant="secondary"
                size="medium"
                class="mt-(--fp-space-12) w-full"
                @click="callOffice(exchange.response.phone)"
              >
                관리사무소에 문의하기
              </AppButton>
            </template>
          </div>

          <p
            v-if="exchange.response"
            class="type-caption mt-(--fp-space-8) break-keep text-(--fp-text-secondary)"
          >
            {{
              exchange.response.answered
                ? 'AI 답변은 참고용이에요. 정확한 내용은 원문 규정을 확인해 주세요'
                : '규정 문서에 없는 내용은 추측해서 답하지 않아요'
            }}
          </p>
        </li>
      </ol>
    </main>

    <form
      class="sticky bottom-0 flex items-center gap-(--fp-space-8) border-t border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-12)"
      @submit.prevent="submit"
    >
      <!-- 요청 중에도 포커스가 남도록 disabled가 아니라 readonly -->
      <input
        :value="draft"
        type="text"
        aria-label="규정 질문"
        placeholder="규정에 대해 물어보세요"
        autocomplete="off"
        enterkeyhint="send"
        :maxlength="QUESTION_MAX_LENGTH"
        :readonly="isAsking"
        class="type-body-m h-[48px] min-w-0 flex-1 rounded-(--fp-radius-md) border border-(--fp-border-strong) bg-(--fp-bg-default) px-(--fp-space-16) text-(--fp-text-primary) outline-none focus:border-(--fp-border-brand) focus:inset-ring focus:inset-ring-(--fp-border-brand)"
        @input="onInput"
      />
      <button
        type="submit"
        aria-label="질문 보내기"
        class="send-button flex size-[48px] shrink-0 cursor-pointer items-center justify-center rounded-(--fp-radius-md) bg-(--fp-brand-primary) text-(--fp-text-inverse) disabled:cursor-default disabled:bg-(--fp-bg-muted) disabled:text-(--fp-text-secondary)"
        :disabled="isAsking || !draft.trim()"
      >
        <AppIcon name="send" :size="20" />
      </button>
    </form>
  </template>

  <!-- 시설을 불러오는 중. 보이는 로딩 표시는 두지 않는다 (FacilityDetailView와 같음) -->
  <main v-else class="flex flex-1 flex-col" aria-busy="true" />
</template>

<style scoped>
.chip {
  display: flex;
  align-items: center;
  min-height: 36px;
  padding-inline: var(--fp-space-16);
  border: 1px solid var(--fp-border-strong);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
  color: var(--fp-text-secondary);
}

/* 누르는 영역은 44px, 포커스 테두리는 보이는 칩 둘레에 그린다 */
.chip-target:focus-visible {
  outline: none;
}

.chip-target:focus-visible .chip {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.chip-target:disabled .chip {
  background: var(--fp-bg-muted);
}

.send-button:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.card {
  min-width: 0;
  padding: var(--fp-space-16);
  border: 1px solid var(--fp-border-default);
  border-radius: var(--fp-radius-lg);
  background: var(--fp-bg-default);
}

/* 원문의 줄바꿈·탭은 살리되, 탭과 긴 낱말이 360px을 넘지 않게 한다 */
.source-text {
  white-space: pre-wrap;
  tab-size: 2;
  word-break: keep-all;
  overflow-wrap: anywhere;
}
</style>
