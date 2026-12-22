import { ref } from 'vue'

import { ApiError } from '@/api/types'
import { registerWaitlist } from '@/api/waitlist'
import { useToastStore } from '@/stores/useToastStore'

/**
 * 슬롯 대기 등록. 결과는 토스트로 알리고, 성공·실패 모두 refresh()로 슬롯 상태를 다시 조회한다.
 * 같은 슬롯은 요청과 재조회가 끝날 때까지 다시 보내지 않는다. register는 reject하지 않는다.
 */
export function useWaitlistRegistration(refresh: () => Promise<void>) {
  const toast = useToastStore()
  const pendingSlotIds = ref(new Set<number>())

  function isRegistering(slotId: number): boolean {
    return pendingSlotIds.value.has(slotId)
  }

  async function register(slotId: number): Promise<void> {
    if (isRegistering(slotId)) return
    pendingSlotIds.value.add(slotId)
    try {
      const { rank } = await registerWaitlist(slotId)
      toast.success(`대기 등록했어요. 내 순번은 ${rank}번이에요`)
    } catch (reason) {
      // 401은 로그인 화면으로 이동하므로 토스트를 띄우지 않는다
      if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
      toast.error(reason instanceof Error ? reason.message : String(reason))
    } finally {
      await refresh()
      pendingSlotIds.value.delete(slotId)
    }
  }

  return { register, isRegistering }
}
