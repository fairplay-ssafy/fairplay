import { onMounted, onUnmounted, shallowRef, toValue, watch, type MaybeRefOrGetter } from 'vue'

/** 홈 카드·대기 순번·알림 배지의 조회 주기 (docs/requirements.md 3번) */
export const POLLING_INTERVAL_MS = 10_000

/** 응답 지연 결제(PAY-c)의 결과 확인 주기 (docs/requirements.md "결제 지연 확인 2초", docs/api-spec.md 5번) */
export const PAYMENT_POLLING_INTERVAL_MS = 2_000

interface UsePollingOptions {
  /** 거짓이면 조회하지 않는다. 생략하면 화면에 있는 동안 계속 조회한다 */
  enabled?: MaybeRefOrGetter<boolean>
}

/**
 * 주기 조회. 첫 조회도 여기서 하고, 탭이 숨겨지면 멈췄다가 돌아오면 바로 다시 조회한다.
 * 실패해도 마지막 data를 남기고 같은 주기로 계속한다. 컴포넌트 setup에서만 부른다.
 */
export function usePolling<T>(
  fn: (interval: boolean) => Promise<T>,
  intervalMs: number,
  { enabled = true }: UsePollingOptions = {},
) {
  const data = shallowRef<T | null>(null)
  const error = shallowRef<Error | null>(null)

  let isMounted = false
  let timer: ReturnType<typeof setTimeout> | undefined
  // 가장 최근 요청의 번호. 응답이 왔을 때 번호가 다르면 이미 지난 요청이라 버린다
  let latestRequest = 0

  async function fetchData(interval: boolean): Promise<void> {
    if (!isMounted || !toValue(enabled)) return
    clearTimeout(timer)
    const request = ++latestRequest
    try {
      const result = await fn(interval)
      if (request !== latestRequest) return
      error.value = null
      data.value = result
    } catch (reason) {
      if (request !== latestRequest) return
      error.value = reason instanceof Error ? reason : new Error(String(reason))
    }
    // 위에서 값을 바꾸는 사이 enabled가 꺼지거나 새 조회가 시작됐으면 예약하지 않는다
    if (request === latestRequest && !document.hidden)
      timer = setTimeout(() => void fetchData(true), intervalMs)
  }

  /** 새로 조회한다. 진행 중인 요청의 결과는 버린다. 멈춘 상태(enabled가 거짓)면 아무 일도 하지 않는다 */
  function refresh(): Promise<void> {
    return fetchData(false)
  }

  function stop(): void {
    clearTimeout(timer)
    latestRequest += 1
  }

  function onVisibilityChange(): void {
    if (document.hidden) clearTimeout(timer)
    else void refresh()
  }

  // sync: 로그아웃처럼 enabled가 꺼진 직후에 온 응답도 버린다
  watch(
    () => toValue(enabled),
    (isEnabled) => {
      if (isEnabled) void refresh()
      else stop()
    },
    { flush: 'sync' },
  )

  onMounted(() => {
    isMounted = true
    document.addEventListener('visibilitychange', onVisibilityChange)
    void refresh()
  })
  onUnmounted(() => {
    isMounted = false
    document.removeEventListener('visibilitychange', onVisibilityChange)
    stop()
  })

  return { data, error, refresh }
}
