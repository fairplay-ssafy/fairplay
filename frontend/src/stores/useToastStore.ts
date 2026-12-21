import { ref } from 'vue'
import { defineStore } from 'pinia'

export interface Toast {
  /** 같은 문구를 다시 띄워도 새 토스트로 그리고 읽히게 한다 */
  id: number
  type: 'success' | 'error'
  message: string
}

const DURATION_MS = 4000

/** 한 번에 하나만 보여 준다. 새 토스트가 이전 것을 바꾸고, 화면을 옮겨도 남는다 */
export const useToastStore = defineStore('toast', () => {
  const toast = ref<Toast | null>(null)
  let lastId = 0
  let timer: ReturnType<typeof setTimeout> | undefined

  function show(type: Toast['type'], message: string): void {
    clearTimeout(timer)
    lastId += 1
    toast.value = { id: lastId, type, message }
    timer = setTimeout(() => {
      toast.value = null
    }, DURATION_MS)
  }

  function success(message: string): void {
    show('success', message)
  }

  /** API 오류는 ApiError의 message를 그대로 넘긴다 */
  function error(message: string): void {
    show('error', message)
  }

  return { toast, success, error }
})
