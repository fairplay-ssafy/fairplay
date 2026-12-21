import { computed, onMounted, onUnmounted, ref, watch, type Ref } from 'vue'

import { getServerTimeOffsetMs } from '@/api/client'
import { getServerTime } from '@/api/time'

let pendingSync: Promise<void> | null = null

/** 서버 시각 offset을 다시 맞춘다. 타이머가 여러 개여도 요청은 하나다. 실패하면 기존 offset을 쓴다. */
function syncServerTime(): Promise<void> {
  pendingSync ??= getServerTime()
    .then(
      () => undefined, // offset은 client.ts가 응답 헤더로 갱신한다
      () => undefined,
    )
    .finally(() => {
      pendingSync = null
    })
  return pendingSync
}

/** 남은 시간을 "m:ss"로 바꾼다. 1초 미만은 버린다. */
export function formatRemaining(ms: number): string {
  const totalSeconds = Math.floor(ms / 1000)
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  return `${minutes}:${String(seconds).padStart(2, '0')}`
}

interface UseCountdownOptions {
  /** 남은 시간이 0이 되면 부른다. 같은 expiresAt이면 시각 보정으로 남은 시간이 다시 늘었을 때만 또 부른다 */
  onExpire?: () => void
}

/**
 * 결제 기한 타이머. 기기 시계 대신 X-Server-Time으로 보정한 시각을 쓴다.
 * 표시용일 뿐이고, 만료 판단은 항상 서버 응답을 따른다.
 */
export function useCountdown(
  expiresAt: Ref<string | null>,
  { onExpire }: UseCountdownOptions = {},
) {
  const getServerNow = () => Date.now() + getServerTimeOffsetMs()
  const serverNow = ref(getServerNow())
  let isMounted = false
  let timer: ReturnType<typeof setInterval> | undefined
  // onExpire를 이미 부른 기한. null이 됐다가 같은 값으로 돌아와도 다시 부르지 않게 남겨 둔다
  let notifiedExpiresAt: string | null = null

  const remainingMs = computed(() => {
    if (!expiresAt.value) return 0
    return Math.max(0, new Date(expiresAt.value).getTime() - serverNow.value)
  })

  const label = computed(() => formatRemaining(remainingMs.value))

  function tick(): void {
    if (!isMounted || document.hidden) return
    serverNow.value = getServerNow()
    if (!expiresAt.value) return

    const isNotified = notifiedExpiresAt === expiresAt.value
    if (remainingMs.value === 0 && !isNotified) {
      notifiedExpiresAt = expiresAt.value
      onExpire?.()
    } else if (remainingMs.value >= 1000 && isNotified) {
      // 시각을 다시 맞춰 보니 아직 남았다. 진짜 0초에 다시 부른다
      notifiedExpiresAt = null
    }
  }

  function onVisibilityChange(): void {
    if (document.hidden) return
    tick()
    void syncServerTime().then(tick)
  }

  watch(expiresAt, tick)

  onMounted(() => {
    isMounted = true
    timer = setInterval(tick, 1000)
    document.addEventListener('visibilitychange', onVisibilityChange)
    tick()
  })
  onUnmounted(() => {
    isMounted = false
    clearInterval(timer)
    document.removeEventListener('visibilitychange', onVisibilityChange)
  })

  return { remainingMs, label }
}
