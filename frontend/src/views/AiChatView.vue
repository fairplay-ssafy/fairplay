<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { useRoute } from 'vue-router'

import { chatWithAi } from '@/api/ai'
import { getFacility } from '@/api/facility'
import { getServerTimeOffsetMs } from '@/api/client'
import { ApiError, type FacilityDetailResponse } from '@/api/types'
import AppIcon from '@/components/common/AppIcon.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import { toHistory } from '@/components/facility/aiChat'
import AiIntro from '@/components/facility/AiIntro.vue'
import AiReply from '@/components/facility/AiReply.vue'
import { useGeolocation } from '@/composables/useGeolocation'
import { useAiChatStore, type AiExchange } from '@/stores/useAiChatStore'
import { useAuthStore } from '@/stores/useAuthStore'
import { useToastStore } from '@/stores/useToastStore'
import { toSeoulDate } from '@/utils/format'

/**
 * AI 대화 (Figma Design AI a~e). 하단 탭 "AI 추천"(ai)과 시설 상세의 "AI에게 물어보기"(facility-rules)가 같이 쓴다.
 * 엔진은 같고 첫 화면 소개만 다르다
 */
const route = useRoute()
const auth = useAuthStore()
const toast = useToastStore()
const chat = useAiChatStore()
const { coordinates, requestLocation } = useGeolocation()

/** docs/api-spec.md: message는 앞뒤 공백을 뺀 1~200자 */
const MESSAGE_MAX_LENGTH = 200

/** 시설 페이지에서 연 대화면 그 시설, AI 탭이면 null */
const facilityId = computed(() =>
  route.name === 'facility-rules' ? Number(route.params.facilityId) : null,
)

const facility = shallowRef<FacilityDetailResponse | null>(null)
const facilityError = shallowRef<Error | null>(null)
const exchanges = shallowRef<AiExchange[]>([])
const draft = ref('')
const today = shallowRef('')
const list = useTemplateRef<HTMLOListElement>('list')

const isAsking = computed(() => exchanges.value.some((item) => item.response === null))
const isReady = computed(() => facilityId.value === null || facility.value !== null)
const placeholder = computed(() =>
  facilityId.value === null ? '언제, 어디서, 어떤 운동을 하시나요?' : '이 시설에 대해 물어보세요',
)

/** 화면이 바뀌면 늘린다. 그 전에 보낸 시설 조회 결과는 버린다 */
let generation = 0

async function open(): Promise<void> {
  const current = ++generation
  const id = facilityId.value
  facility.value = null
  facilityError.value = null
  draft.value = ''
  exchanges.value = [...chat.threadOf(auth.user?.userId ?? null, String(id ?? 'home'))]
  today.value = toSeoulDate(Date.now() + getServerTimeOffsetMs())
  if (id === null) {
    requestLocation()
    return
  }
  try {
    const result = await getFacility(id)
    if (current === generation) facility.value = result
  } catch (reason) {
    if (current !== generation) return
    facilityError.value = reason instanceof Error ? reason : new Error(String(reason))
  }
}

watch(
  () => [route.name, route.params.facilityId],
  () => {
    if (route.name === 'facility-rules' || route.name === 'ai') void open()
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
  const message = text.trim().slice(0, MESSAGE_MAX_LENGTH)
  if (!message || isAsking.value) return

  const current = generation
  const id = facilityId.value
  // 화면을 벗어나도 답이 대화에 남도록 저장소의 배열에 직접 넣는다
  const thread = chat.threadOf(auth.user?.userId ?? null, String(id ?? 'home'))
  const history = toHistory(thread)
  const exchangeId = chat.nextId()
  const sync = () => {
    if (current !== generation) return false
    exchanges.value = [...thread]
    return true
  }
  thread.push({ id: exchangeId, question: message, response: null })
  sync()
  void scrollToLatest()

  try {
    const response = await chatWithAi({
      message,
      facilityId: id ?? undefined,
      lat: coordinates.value?.lat,
      lng: coordinates.value?.lng,
      history,
    })
    const index = thread.findIndex((item) => item.id === exchangeId)
    if (index >= 0) thread[index] = { id: exchangeId, question: message, response }
    if (sync()) void scrollToLatest()
  } catch (reason) {
    const index = thread.findIndex((item) => item.id === exchangeId)
    if (index >= 0) thread.splice(index, 1)
    if (!sync()) return
    // 다시 보낼 수 있게 남긴다. 칩을 누른 경우 쓰던 글이 있으면 덮지 않는다
    if (!draft.value.trim()) draft.value = message
    // 401은 로그인 화면으로 이동하므로 토스트를 띄우지 않는다
    if (reason instanceof ApiError && reason.code !== 'UNAUTHORIZED') toast.error(reason.message)
  }
}

/** 입력 칸의 글을 보낸다. 입력 칸은 비우고, 실패하면 ask가 되돌린다 */
function submit(): void {
  const message = draft.value.trim()
  if (!message || isAsking.value) return
  draft.value = ''
  void ask(message)
}

// v-model은 조합이 끝나야 값을 바꾸는 입력기가 있어, 글자를 치는 즉시 버튼이 켜지도록 직접 받는다
function onInput(event: Event): void {
  if (event.target instanceof HTMLInputElement) draft.value = event.target.value
}
</script>

<template>
  <NavHeader
    v-if="facilityId !== null"
    title="AI에게 물어보기"
    :fallback="`/facilities/${facilityId}`"
  />
  <header
    v-else
    class="flex h-[56px] shrink-0 items-center bg-(--fp-bg-default) px-(--fp-space-20)"
  >
    <h1 class="type-title-s text-(--fp-text-primary)">AI 추천</h1>
  </header>

  <main v-if="facilityError" class="flex flex-1 items-center justify-center p-(--fp-space-20)">
    <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
      {{ facilityError.message }}
    </p>
  </main>

  <template v-else-if="isReady">
    <main class="flex flex-1 flex-col px-(--fp-space-20) py-(--fp-space-16)">
      <AiIntro
        v-if="!exchanges.length"
        :facility="
          facility && { name: facility.name, sports: facility.spaces.map((space) => space.sport) }
        "
        @ask="ask"
      />

      <ol
        v-else
        ref="list"
        role="log"
        :aria-busy="isAsking"
        class="flex flex-col gap-(--fp-space-24)"
      >
        <li v-for="exchange in exchanges" :key="exchange.id" class="flex flex-col">
          <p
            class="type-body-m max-w-[85%] self-end rounded-(--fp-radius-lg) bg-(--fp-brand-subtle) px-(--fp-space-16) py-(--fp-space-12) wrap-anywhere break-keep whitespace-pre-wrap text-(--fp-brand-on-subtle)"
          >
            {{ exchange.question }}
          </p>

          <div class="mt-(--fp-space-12) flex min-w-0 flex-col">
            <div v-if="!exchange.response" class="flex items-center gap-(--fp-space-8)">
              <span
                class="block size-[20px] animate-spin rounded-(--fp-radius-full) border-2 border-(--fp-brand-primary) border-t-transparent motion-reduce:animate-none"
                aria-hidden="true"
              />
              <span class="sr-only">답변을 기다리는 중</span>
            </div>
            <AiReply v-else :response="exchange.response" :today="today" @ask="ask" />
          </div>
        </li>
      </ol>
    </main>

    <form
      :class="facilityId === null ? 'bottom-[65px]' : 'bottom-0'"
      class="sticky flex items-center gap-(--fp-space-8) border-t border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-12)"
      @submit.prevent="submit"
    >
      <!-- 요청 중에도 포커스가 남도록 disabled가 아니라 readonly -->
      <input
        :value="draft"
        type="text"
        :aria-label="placeholder"
        :placeholder="placeholder"
        autocomplete="off"
        enterkeyhint="send"
        :maxlength="MESSAGE_MAX_LENGTH"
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
.send-button:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
