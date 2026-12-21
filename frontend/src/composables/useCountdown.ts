import { computed, onMounted, onUnmounted, ref, type Ref } from 'vue'

import { getServerTimeOffsetMs } from '@/api/client'

/** 남은 시간을 "m:ss"로 바꾼다. 1초 미만은 버린다. */
export function formatRemaining(ms: number): string {
  const totalSeconds = Math.floor(ms / 1000)
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  return `${minutes}:${String(seconds).padStart(2, '0')}`
}

/**
 * 결제 기한 타이머. 기기 시계 대신 X-Server-Time으로 보정한 시각을 쓴다.
 * 표시용일 뿐이고, 만료 판단은 항상 서버 응답을 따른다.
 */
export function useCountdown(expiresAt: Ref<string | null>) {
  const now = ref(Date.now())
  let timer: ReturnType<typeof setInterval> | undefined

  onMounted(() => {
    timer = setInterval(() => {
      now.value = Date.now()
    }, 1000)
  })
  onUnmounted(() => clearInterval(timer))

  const remainingMs = computed(() => {
    if (!expiresAt.value) return 0
    const serverNow = now.value + getServerTimeOffsetMs()
    return Math.max(0, new Date(expiresAt.value).getTime() - serverNow)
  })

  const label = computed(() => formatRemaining(remainingMs.value))

  return { remainingMs, label }
}
