<script setup lang="ts">
import { computed, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { getMyReservations } from '@/api/reservation'
import type { MyReservationListItem, ReservationTab } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import AppHeader from '@/components/common/AppHeader.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import HeldReservationItem from '@/components/reservation/HeldReservationItem.vue'
import ReservationItem from '@/components/reservation/ReservationItem.vue'
import { POLLING_INTERVAL_MS, usePolling } from '@/composables/usePolling'
import { isFreeSuccession, pastReservationNote } from '@/constants/statusLabels'
import { formatMonth, toMonthKey } from '@/utils/format'

const route = useRoute()
const router = useRouter()

const TABS: { name: ReservationTab; label: string }[] = [
  { name: 'upcoming', label: '예정' },
  { name: 'past', label: '지난' },
]

/** 탭은 ?tab=past로 남겨 새로고침·뒤로 가기에도 유지한다. 없거나 다른 값이면 예정 */
const tab = computed<ReservationTab>(() => (route.query.tab === 'past' ? 'past' : 'upcoming'))

// 응답이 어느 탭의 것인지 함께 남긴다. 탭을 바꾼 직후에는 이전 탭의 목록을 새 탭에 그리지 않는다
const { data, error, refresh } = usePolling(async () => {
  const requestedTab = tab.value
  return { tab: requestedTab, response: await getMyReservations(requestedTab) }
}, POLLING_INTERVAL_MS)

// 늦게 온 이전 탭의 응답은 usePolling이 버린다
watch(tab, () => void refresh())

const current = computed(() => (data.value?.tab === tab.value ? data.value.response : null))
/** 건수는 두 탭 모두 오므로 이전 탭의 응답이어도 쓴다. 첫 응답 전에는 숫자를 빼고 보여 준다 */
const counts = computed(() => data.value?.response.counts ?? null)

function selectTab(name: ReservationTab): void {
  if (name === tab.value) return
  const query = { ...route.query }
  if (name === 'past') query.tab = 'past'
  else delete query.tab
  void router.replace({ query })
}

/** 탭 목록의 왼쪽·오른쪽 화살표 이동 (WAI-ARIA tabs) */
async function onTabKeydown(event: KeyboardEvent): Promise<void> {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  event.preventDefault()
  const index = TABS.findIndex((item) => item.name === tab.value)
  const next = (index + (event.key === 'ArrowRight' ? 1 : TABS.length - 1)) % TABS.length
  const name = TABS[next]?.name
  if (!name) return
  selectTab(name)
  await nextTick()
  document.getElementById(`reservation-tab-${name}`)?.focus()
}

interface Group {
  key: string
  title: string
  items: MyReservationListItem[]
}

/** 예정: HELD(유료·무료 승계)와 CONFIRMED로 묶는다. 묶음 안의 순서는 서버 정렬 그대로다 */
const upcomingGroups = computed<Group[]>(() => {
  const items = current.value?.items ?? []
  const held = items.filter((item) => item.status === 'HELD')
  return [
    {
      key: 'held',
      title: '결제가 필요해요',
      items: held.filter((item) => !isFreeSuccession(item)),
    },
    {
      key: 'held-free',
      title: '예약 확정이 필요해요',
      items: held.filter((item) => isFreeSuccession(item)),
    },
    {
      key: 'confirmed',
      title: '다가오는 예약',
      items: items.filter((item) => item.status !== 'HELD'),
    },
  ].filter((group) => group.items.length > 0)
})

/** 지난: 이용 일시(서울 시간)의 년-월로 묶는다. 서버가 최신순으로 주므로 이어진 항목끼리 묶는다 */
const pastGroups = computed<Group[]>(() => {
  const groups: Group[] = []
  for (const item of current.value?.items ?? []) {
    const key = toMonthKey(item.slot.startAt)
    const last = groups.at(-1)
    if (last?.key === key) last.items.push(item)
    else groups.push({ key, title: formatMonth(item.slot.startAt), items: [item] })
  }
  return groups
})
</script>

<template>
  <AppHeader title="내 예약" />

  <div
    role="tablist"
    aria-label="내 예약"
    class="flex h-[48px] shrink-0 bg-(--fp-bg-default)"
    @keydown="onTabKeydown"
  >
    <button
      v-for="item in TABS"
      :id="`reservation-tab-${item.name}`"
      :key="item.name"
      type="button"
      role="tab"
      :aria-selected="item.name === tab"
      aria-controls="reservation-tabpanel"
      :tabindex="item.name === tab ? 0 : -1"
      class="flex-1 border-b-2"
      :class="
        item.name === tab
          ? 'type-body-s-strong border-(--fp-brand-primary) text-(--fp-text-brand)'
          : 'type-body-s border-transparent text-(--fp-text-secondary)'
      "
      @click="selectTab(item.name)"
    >
      {{ counts ? `${item.label} ${counts[item.name]}` : item.label }}
    </button>
  </div>

  <main class="flex flex-1 flex-col">
    <!-- main에 다른 role을 주면 본문 랜드마크가 사라지므로 탭 패널은 안쪽 div에 둔다 -->
    <div
      id="reservation-tabpanel"
      role="tabpanel"
      :aria-labelledby="`reservation-tab-${tab}`"
      tabindex="0"
      class="flex flex-1 flex-col"
    >
      <div
        v-if="!current && error"
        class="flex flex-1 items-center justify-center p-(--fp-space-20)"
      >
        <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
          {{ error.message }}
        </p>
      </div>

      <div
        v-else-if="current && current.items.length === 0"
        class="flex flex-1 items-center justify-center py-(--fp-space-40)"
      >
        <EmptyState
          icon="calendar"
          title="아직 예약이 없어요"
          description="홈에서 시설을 찾아 시간을 골라 보세요"
        >
          <AppButton variant="secondary" size="medium" :to="{ name: 'home' }">
            시설 찾아보기
          </AppButton>
        </EmptyState>
      </div>

      <div v-else-if="current" class="flex flex-col gap-(--fp-space-24) p-(--fp-space-20)">
        <section v-for="group in tab === 'upcoming' ? upcomingGroups : pastGroups" :key="group.key">
          <h2
            :class="
              tab === 'upcoming'
                ? 'type-body-l-strong text-(--fp-text-primary)'
                : 'type-caption text-(--fp-text-secondary)'
            "
          >
            {{ group.title }}
          </h2>
          <ul class="mt-(--fp-space-12) flex flex-col gap-(--fp-space-12)">
            <li v-for="item in group.items" :key="item.reservationId">
              <HeldReservationItem v-if="item.status === 'HELD'" :item="item" @expire="refresh" />
              <ReservationItem
                v-else
                :item="item"
                :to="{ name: 'reservation-detail', params: { reservationId: item.reservationId } }"
                :detail="tab === 'upcoming' ? item.slot.spaceName : pastReservationNote(item)"
              />
            </li>
          </ul>
        </section>
      </div>
    </div>
  </main>
</template>
