<script setup lang="ts">
import { computed, watch } from 'vue'

import { getMyActiveReservations } from '@/api/reservation'
import { ApiError, type ActiveReservationItem, type ReservationType } from '@/api/types'
import { POLLING_INTERVAL_MS, usePolling } from '@/composables/usePolling'
import { useSuccessionConfirm } from '@/composables/useSuccessionConfirm'
import { activeReservationTitles } from '@/constants/statusLabels'
import { useAuthStore } from '@/stores/useAuthStore'
import ActiveReservationCard from './ActiveReservationCard.vue'

/**
 * 홈 결제 필요 카드 영역 (docs/api-spec.md 6번 GET /api/me/reservations/active).
 * 로그인했을 때만 10초마다 조회한다. 사용자가 바뀌면 HomeView가 :key로 새로 만든다.
 * 결과가 없거나(빈 배열·아직 응답 없음) 실패해서 data가 없으면 아무것도 그리지 않는다.
 * enabled가 꺼져 data·error가 모두 null인 상태도 로딩으로 보지 않고 숨긴다
 */
const auth = useAuthStore()

const { data, error, refresh } = usePolling(getMyActiveReservations, POLLING_INTERVAL_MS, {
  enabled: () => auth.status === 'signedIn',
})

// 무료 승계 카드의 [예약 확정]. 성공하면 확정 상세로, 409 등은 토스트 뒤 다시 조회한다
const { confirm, isConfirming } = useSuccessionConfirm(refresh)

// 세션이 끊겼으면 로그인 화면으로 보내지 않고 비로그인으로만 바꾼다 (홈은 공개 화면). 영역은 HomeView v-if로 사라진다
watch(error, (reason) => {
  if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') auth.markSignedOut()
})

const TYPE_ORDER: ReservationType[] = ['NORMAL', 'SUCCESSION']

/** type별 묶음. 묶음 안의 카드는 서버 순서 그대로다 */
const groups = computed(() =>
  TYPE_ORDER.map((type) => ({
    type,
    items: (data.value?.items ?? []).filter((item: ActiveReservationItem) => item.type === type),
  })).filter((group) => group.items.length > 0),
)
</script>

<template>
  <!-- Design: 검색창 아래 16, 카드 아래 종목 칩까지 16. 칩 줄의 mt 12와 칩 누르는 영역 위 여백 4로 16이 된다 -->
  <div
    v-if="groups.length > 0"
    class="mx-(--fp-space-20) mt-(--fp-space-16) flex flex-col gap-(--fp-space-16)"
  >
    <section
      v-for="group in groups"
      :key="group.type"
      :aria-labelledby="`active-reservations-${group.type}`"
    >
      <h3 :id="`active-reservations-${group.type}`" class="type-caption text-(--fp-text-secondary)">
        {{ activeReservationTitles[group.type] }}
      </h3>
      <!-- 카드가 여럿이면 카드마다 Primary 버튼이 있다. "Primary는 한 화면에 1개"의 예외로 사람이 정했다 (#62 계획 3번) -->
      <ul class="mt-(--fp-space-8) flex flex-col gap-(--fp-space-12)">
        <li v-for="item in group.items" :key="item.reservationId">
          <ActiveReservationCard
            :item="item"
            :confirming="isConfirming(item.reservationId)"
            @expire="refresh"
            @confirm="confirm(item.reservationId)"
          />
        </li>
      </ul>
    </section>
  </div>
</template>
