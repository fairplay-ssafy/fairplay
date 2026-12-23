import { ref } from 'vue'
import { useRouter } from 'vue-router'

import { confirmReservation } from '@/api/reservation'
import { ApiError, type ErrorCode } from '@/api/types'
import { useToastStore } from '@/stores/useToastStore'

/** 다시 보내도 결과가 같은 오류. 토스트 뒤 다시 조회해 최신 상태(만료·넘어간 자리 등)를 보여 준다 */
const FINAL_CONFIRM_ERRORS: ErrorCode[] = ['INVALID_STATE', 'FORBIDDEN', 'NOT_FOUND']

/**
 * 무료 승계 예약 수락 (docs/api-spec.md 5번 POST /api/reservations/{id}/confirm).
 * 성공하면 확정 상세로 간다. 결제 화면에서는 뒤로 가기로 돌아오지 않게 replace, 홈·대기 목록에서는 push(navigation 옵션).
 * 409·403·404는 서버 message 토스트 뒤 refresh(),
 * 500·네트워크는 다시 누를 수 있게 토스트만 띄운다. 401은 로그인 화면으로 가므로 토스트를 띄우지 않는다.
 * 같은 예약은 요청이 끝날 때까지 다시 보내지 않는다. confirm은 reject하지 않는다
 */
export function useSuccessionConfirm(
  refresh: () => Promise<void>,
  { navigation = 'push' }: { navigation?: 'push' | 'replace' } = {},
) {
  const router = useRouter()
  const toast = useToastStore()
  const pendingIds = ref(new Set<number>())

  function isConfirming(reservationId: number): boolean {
    return pendingIds.value.has(reservationId)
  }

  async function confirm(reservationId: number): Promise<void> {
    if (isConfirming(reservationId)) return
    pendingIds.value.add(reservationId)
    try {
      const result = await confirmReservation(reservationId)
      const target = { name: 'reservation-detail', params: { reservationId: result.reservationId } }
      await (navigation === 'replace' ? router.replace(target) : router.push(target))
    } catch (reason) {
      if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
      toast.error(reason instanceof Error ? reason.message : String(reason))
      if (reason instanceof ApiError && FINAL_CONFIRM_ERRORS.includes(reason.code)) await refresh()
    } finally {
      pendingIds.value.delete(reservationId)
    }
  }

  return { confirm, isConfirming }
}
