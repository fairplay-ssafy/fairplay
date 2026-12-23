import { defineStore } from 'pinia'
import { ref } from 'vue'

import type { AiChatResponse } from '@/api/types'

export interface AiExchange {
  id: number
  question: string
  /** 응답을 기다리는 동안 null */
  response: AiChatResponse | null
}

/**
 * AI 대화. 결과의 시설을 보고 돌아와도 남도록 화면 밖에 둔다. 저장소에는 남기지 않고, 사용자가 바뀌면 비운다.
 * 대화는 AI 탭('home')과 시설마다 따로다
 */
export const useAiChatStore = defineStore('aiChat', () => {
  const ownerId = ref<number | null>(null)
  const threads = ref<Record<string, AiExchange[]>>({})
  let lastId = 0

  function threadOf(userId: number | null, key: string): AiExchange[] {
    if (ownerId.value !== userId) {
      ownerId.value = userId
      threads.value = {}
    }
    threads.value[key] ??= []
    return threads.value[key]
  }

  function nextId(): number {
    lastId += 1
    return lastId
  }

  return { threadOf, nextId }
})
