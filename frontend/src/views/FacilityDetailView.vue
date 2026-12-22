<script setup lang="ts">
import { computed, nextTick, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter, type LocationQuery } from 'vue-router'

import { getServerTimeOffsetMs } from '@/api/client'
import { getFacility, getFacilitySlots } from '@/api/facility'
import { createReservation } from '@/api/reservation'
import {
  ApiError,
  type FacilityDetailResponse,
  type FacilitySlot,
  type SlotFullData,
} from '@/api/types'
import EmptyState from '@/components/common/EmptyState.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import SlotCard from '@/components/common/SlotCard.vue'
import FacilityInfoPanel from '@/components/facility/FacilityInfoPanel.vue'
import FavoriteButton from '@/components/facility/FavoriteButton.vue'
import SlotFullSheet from '@/components/facility/SlotFullSheet.vue'
import { POLLING_INTERVAL_MS, usePolling } from '@/composables/usePolling'
import { useWaitlistRegistration } from '@/composables/useWaitlistRegistration'
import { useAuthStore } from '@/stores/useAuthStore'
import { useToastStore } from '@/stores/useToastStore'
import { addDays, formatDateChip, formatPrice, toSeoulDate } from '@/utils/format'

/**
 * 시설 상세 (Figma Design FACILITY b). 비로그인도 본다.
 * 탭·코트·날짜는 ?tab=info&spaceId=&date=로 남겨 새로고침·뒤로 가기에도 유지한다. 기본값(예약 시간 탭,
 * 첫 번째 코트, 오늘)은 쿼리에서 뺀다.
 */
const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

type FacilityTab = 'slots' | 'info'

const TABS: { name: FacilityTab; label: string }[] = [
  { name: 'slots', label: '예약 시간' },
  { name: 'info', label: '시설 정보' },
]

/** 날짜 칩은 오늘 ~ +7일 (docs/api-spec.md 4번 슬롯 목록) */
const DATE_CHIP_COUNT = 8
/** 슬롯 한 칸의 길이. 기준 문서의 슬롯 단위가 2시간이라 상수 문구로 쓴다 */
const SLOT_HOURS_LABEL = '2시간'

const facilityId = computed(() => Number(route.params.facilityId))

const facility = shallowRef<FacilityDetailResponse | null>(null)
const facilityError = shallowRef<Error | null>(null)
const isPhotoBroken = ref(false)
let latestFacilityRequest = 0

/** 오늘(서울 날짜). 기기 시계 대신 X-Server-Time 보정값으로 구하고, 응답을 받을 때마다 다시 구한다 */
const today = ref(currentSeoulDate())

function currentSeoulDate(): string {
  return toSeoulDate(Date.now() + getServerTimeOffsetMs())
}

async function loadFacility(id: number): Promise<void> {
  const request = ++latestFacilityRequest
  facility.value = null
  facilityError.value = null
  isPhotoBroken.value = false
  try {
    const result = await getFacility(id)
    if (request !== latestFacilityRequest) return
    today.value = currentSeoulDate()
    facility.value = result
  } catch (reason) {
    if (request !== latestFacilityRequest) return
    facilityError.value = reason instanceof Error ? reason : new Error(String(reason))
  }
}

/** 즐겨찾기 요청이 성공하면 상세를 다시 조회하지 않고 값만 바꾼다 */
function onFavoriteChange(favorite: boolean): void {
  if (facility.value) facility.value = { ...facility.value, favorite }
}

// 다른 시설로 가면(같은 화면 재사용) 다시 조회한다
watch(facilityId, (id) => void loadFacility(id), { immediate: true })

const tab = computed<FacilityTab>(() => (route.query.tab === 'info' ? 'info' : 'slots'))

const spaces = computed(() => facility.value?.spaces ?? [])
const dates = computed(() =>
  Array.from({ length: DATE_CHIP_COUNT }, (_, index) => addDays(today.value, index)),
)

const querySpaceId = computed(() => {
  const value = route.query.spaceId
  return typeof value === 'string' && /^\d+$/.test(value) ? Number(value) : null
})
/** 없거나 이 시설에 없는 코트면 첫 번째 코트 (서버 기본과 같다) */
const selectedSpace = computed(
  () =>
    spaces.value.find((space) => space.spaceId === querySpaceId.value) ?? spaces.value[0] ?? null,
)
const isDefaultSpace = computed(() => selectedSpace.value?.spaceId === spaces.value[0]?.spaceId)

/** 없거나 범위 밖이면 오늘 */
const selectedDate = computed(() => {
  const value = route.query.date
  return typeof value === 'string' && dates.value.includes(value) ? value : today.value
})

/** 기본값과 잘못된 값을 쿼리에서 뺀 결과. 바뀐 것이 없으면 null */
function cleanQuery(query: LocationQuery): LocationQuery | null {
  const next = { ...query }
  if (next.tab !== undefined && next.tab !== 'info') delete next.tab
  if (
    next.date !== undefined &&
    (next.date !== selectedDate.value || selectedDate.value === today.value)
  ) {
    delete next.date
  }
  if (
    next.spaceId !== undefined &&
    (selectedSpace.value?.spaceId !== querySpaceId.value || isDefaultSpace.value)
  ) {
    delete next.spaceId
  }
  const changed = Object.keys(next).length !== Object.keys(query).length
  return changed ? next : null
}

// 코트는 상세가 와야 알 수 있고, 오늘도 첫 응답(X-Server-Time) 뒤에 정확하므로 상세가 온 뒤에 정리한다
watch(
  [() => route.query, facility, today],
  () => {
    if (route.name !== 'facility-detail' || !facility.value) return
    const next = cleanQuery(route.query)
    if (next) void router.replace({ query: next })
  },
  { immediate: true },
)

function updateQuery(key: 'tab' | 'date' | 'spaceId', value: string | null): void {
  const query = { ...route.query }
  if (value === null) delete query[key]
  else query[key] = value
  void router.replace({ query })
}

function selectTab(name: FacilityTab): void {
  if (name !== tab.value) updateQuery('tab', name === 'info' ? 'info' : null)
}

function selectDate(date: string): void {
  updateQuery('date', date === today.value ? null : date)
}

function selectSpace(event: Event): void {
  if (!(event.target instanceof HTMLSelectElement)) return
  const spaceId = Number(event.target.value)
  updateQuery('spaceId', spaceId === spaces.value[0]?.spaceId ? null : String(spaceId))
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
  document.getElementById(`facility-tab-${name}`)?.focus()
}

// 슬롯 목록. 기본값은 보내지 않아 서버 기본(첫 번째 코트, 오늘)을 쓴다
const requestSpaceId = computed(() =>
  isDefaultSpace.value ? undefined : selectedSpace.value?.spaceId,
)
const requestDate = computed(() =>
  selectedDate.value === today.value ? undefined : selectedDate.value,
)
/** 응답이 어느 조건(시설·코트·날짜·사용자)의 것인지. 바뀐 직후에는 이전 목록을 그리지 않는다. 상세 전에는 null */
const slotKey = computed(() =>
  facility.value
    ? [facility.value.facilityId, requestSpaceId.value, requestDate.value, auth.user?.userId].join(
        '|',
      )
    : null,
)

const {
  data: slotData,
  error: slotError,
  refresh: refreshSlots,
} = usePolling(
  async () => {
    const key = slotKey.value
    const response = await getFacilitySlots(facilityId.value, {
      spaceId: requestSpaceId.value,
      date: requestDate.value,
    })
    today.value = currentSeoulDate()
    return { key, response }
  },
  POLLING_INTERVAL_MS,
  { enabled: () => facility.value !== null && tab.value === 'slots' },
)

// 코트·날짜를 바꾸거나 로그인·계정 전환으로 사용자가 바뀌면(내 예약·내 대기 표시) 다시 조회한다.
// 상세가 막 온 때(이전 키가 null)는 enabled가 켜지며 조회하므로 건너뛴다
watch(slotKey, (_key, previous) => {
  if (previous !== null) void refreshSlots()
})

const slots = computed(() =>
  slotData.value?.key === slotKey.value ? slotData.value.response.items : null,
)

function hasDateFieldError(data: unknown): boolean {
  if (typeof data !== 'object' || data === null || !('fields' in data)) return false
  const { fields } = data
  return (
    Array.isArray(fields) &&
    fields.some(
      (field: unknown) =>
        typeof field === 'object' && field !== null && 'field' in field && field.field === 'date',
    )
  )
}

// 날짜가 서버의 오늘 ~ +7일 밖이면(자정을 넘김 등) 날짜를 빼고 오늘로 다시 조회한다
watch(slotError, (error) => {
  if (
    error instanceof ApiError &&
    error.code === 'INVALID_INPUT' &&
    hasDateFieldError(error.data) &&
    route.query.date !== undefined
  ) {
    updateQuery('date', null)
  }
})

const { register: registerSlotWaitlist, isRegistering } = useWaitlistRegistration(refreshSlots)

/** 비로그인이면 로그인 화면으로 보낸다. 로그인 뒤 이 화면(같은 탭·코트·날짜)으로 돌아온다 */
function requireSignIn(): boolean {
  if (auth.status === 'signedIn') return true
  void router.push({ name: 'login', query: { redirect: route.fullPath } })
  return false
}

/** 예약 요청이 진행 중인 슬롯. 요청이 끝나고 화면을 옮기거나 다시 조회할 때까지 그 카드 버튼을 막는다 */
const reservingSlotIds = ref(new Set<number>())

function isSlotBusy(slotId: number): boolean {
  return reservingSlotIds.value.has(slotId) || isRegistering(slotId)
}

/** 선착순에 밀렸을 때 연 시트의 내용. 닫혀도 지우지 않아 닫히는 동안 내용이 남는다 */
const slotFull = shallowRef<{ slot: FacilitySlot; waitingCount: number; message: string } | null>(
  null,
)
const isSlotFullSheetOpen = ref(false)

function isSlotFullData(data: unknown): data is SlotFullData {
  return (
    typeof data === 'object' &&
    data !== null &&
    'waitingCount' in data &&
    typeof data.waitingCount === 'number' &&
    Number.isInteger(data.waitingCount) &&
    data.waitingCount >= 0
  )
}

async function onReserve(slot: FacilitySlot): Promise<void> {
  if (!requireSignIn()) return
  // 다른 슬롯의 예약 요청이 진행 중이어도 무시한다 (먼저 누른 쪽의 결과로 화면이 옮겨 간다)
  if (reservingSlotIds.value.size > 0 || isSlotBusy(slot.slotId)) return
  reservingSlotIds.value.add(slot.slotId)
  try {
    const reservation = await createReservation(slot.slotId)
    // 무료 슬롯은 서버가 바로 확정한다 (docs/api-spec.md 5번). 이동이 끝날 때까지 버튼을 막아 둔다
    await router.push(
      reservation.status === 'CONFIRMED'
        ? { name: 'reservation-detail', params: { reservationId: reservation.reservationId } }
        : { name: 'payment', params: { reservationId: reservation.reservationId } },
    )
  } catch (reason) {
    // 401은 로그인 화면으로 이동하므로 토스트를 띄우지 않는다
    if (reason instanceof ApiError && reason.code === 'UNAUTHORIZED') return
    if (reason instanceof ApiError && reason.code === 'DAILY_LIMIT_EXCEEDED') {
      toast.error(reason.message)
      return
    }
    if (reason instanceof ApiError && reason.code === 'SLOT_FULL' && isSlotFullData(reason.data)) {
      slotFull.value = { slot, waitingCount: reason.data.waitingCount, message: reason.message }
      isSlotFullSheetOpen.value = true
    } else {
      // 마감인데 대기 인원이 없거나 형식이 다르면 시트 없이 서버 문구만 알린다
      toast.error(reason instanceof Error ? reason.message : String(reason))
    }
    await refreshSlots()
  } finally {
    reservingSlotIds.value.delete(slot.slotId)
  }
}

const slotListHeading = useTemplateRef<HTMLElement>('slotListHeading')

/**
 * 포커스가 갈 곳을 잃었으면 그 슬롯 카드의 버튼·링크로, 카드도 없으면(날짜를 바꿈 등) 목록 제목으로 보낸다.
 * 닫히는 시트(사라지는 동안 inert) 안에 남은 포커스도 잃은 것으로 본다. 사용자가 옮긴 포커스는 그대로 둔다
 */
async function restoreSlotFocus(slotId: number): Promise<void> {
  await nextTick()
  const active = document.activeElement
  if (active && active !== document.body && active.isConnected && !active.closest('[inert]')) {
    return
  }
  const button = document
    .getElementById(`facility-slot-${slotId}`)
    ?.querySelector<HTMLElement>('a, button')
  ;(button ?? slotListHeading.value)?.focus({ preventScroll: true })
}

// 시트를 열었던 [예약]은 다시 조회되며 [대기 등록]으로 바뀌어 사라지므로 닫힌 뒤 포커스를 정한다
watch(isSlotFullSheetOpen, (isOpen) => {
  const slotId = slotFull.value?.slot.slotId
  if (!isOpen && slotId !== undefined) void restoreSlotFocus(slotId)
})

/** 시트 [대기 등록하기]: 시트를 닫고(토스트가 시트 버튼을 가린다) 뒤 카드의 [대기 등록]에 진행을 보인다 */
async function onSlotFullRegister(slot: FacilitySlot): Promise<void> {
  isSlotFullSheetOpen.value = false
  if (!requireSignIn()) return
  await registerSlotWaitlist(slot.slotId)
  // 등록 뒤 다시 조회되면 [대기 등록]이 [내 순번 보기] 링크로 바뀌어 포커스가 또 사라진다
  await restoreSlotFocus(slot.slotId)
}

function onWaitlist(slot: FacilitySlot): void {
  if (!requireSignIn()) return
  void registerSlotWaitlist(slot.slotId)
}

/** 목록 제목: `12/5 (금) · 테니스장1` */
const listHeading = computed(() =>
  [formatDateChip(selectedDate.value), selectedSpace.value?.name].filter(Boolean).join(' · '),
)

/** `강남구 · 풋살장 2면`. 종목이 여럿이면 `강남구 · 테니스장, 풋살장`, 공간이 없으면 구만 */
const subtitle = computed(() => {
  const current = facility.value
  if (!current) return ''
  const sports = [...new Set(current.spaces.map((space) => space.sport))]
  if (sports.length === 0) return current.areaName
  if (sports.length === 1) return `${current.areaName} · ${sports[0]} ${current.spaces.length}면`
  return `${current.areaName} · ${sports.join(', ')}`
})

/** `오늘 06:00 – 22:00 · 2시간 6,000원부터`. 값이 없는 부분은 뺀다 (오늘 슬롯이 없으면 줄째 숨김) */
const todaySummary = computed(() => {
  const current = facility.value
  if (!current) return ''
  const parts: string[] = []
  if (current.todayOpenTime && current.todayCloseTime) {
    parts.push(`오늘 ${current.todayOpenTime} – ${current.todayCloseTime}`)
  }
  if (current.minPrice !== null) {
    parts.push(`${SLOT_HOURS_LABEL} ${formatPrice(current.minPrice)}부터`)
  }
  return parts.join(' · ')
})
</script>

<template>
  <NavHeader :title="facility?.name ?? ''">
    <template v-if="facility" #right>
      <FavoriteButton
        :key="facility.facilityId"
        :facility-id="facility.facilityId"
        :favorite="facility.favorite"
        :require-sign-in="requireSignIn"
        @change="onFavoriteChange"
      />
    </template>
  </NavHeader>

  <main v-if="facilityError" class="flex flex-1 items-center justify-center p-(--fp-space-20)">
    <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
      {{ facilityError.message }}
    </p>
  </main>

  <main
    v-else-if="facility"
    class="flex flex-1 flex-col"
    :aria-busy="tab === 'slots' && !slots && !slotError"
  >
    <section
      class="flex items-center gap-(--fp-space-12) bg-(--fp-bg-default) px-(--fp-space-20) py-(--fp-space-20)"
    >
      <img
        v-if="facility.imageUrl && !isPhotoBroken"
        :src="facility.imageUrl"
        alt=""
        class="size-[56px] shrink-0 rounded-(--fp-radius-md) bg-(--fp-bg-muted) object-cover"
        @error="isPhotoBroken = true"
      />
      <div
        v-else
        class="size-[56px] shrink-0 rounded-(--fp-radius-md) bg-(--fp-bg-muted)"
        aria-hidden="true"
      />
      <div class="min-w-0 flex-1">
        <h2 class="type-body-l-strong wrap-anywhere break-keep text-(--fp-text-primary)">
          {{ facility.name }}
        </h2>
        <p class="type-caption mt-(--fp-space-2) wrap-anywhere text-(--fp-text-secondary)">
          {{ subtitle }}
        </p>
        <p v-if="todaySummary" class="type-caption-strong mt-(--fp-space-2) text-(--fp-text-brand)">
          {{ todaySummary }}
        </p>
      </div>
    </section>

    <div
      role="tablist"
      aria-label="시설"
      class="flex h-[48px] shrink-0 border-b border-(--fp-border-default) bg-(--fp-bg-default)"
      @keydown="onTabKeydown"
    >
      <button
        v-for="item in TABS"
        :id="`facility-tab-${item.name}`"
        :key="item.name"
        type="button"
        role="tab"
        :aria-selected="item.name === tab"
        aria-controls="facility-tabpanel"
        :tabindex="item.name === tab ? 0 : -1"
        class="focus-ring -mb-px flex-1 cursor-pointer border-b-2"
        :class="
          item.name === tab
            ? 'type-body-s-strong border-(--fp-brand-primary) text-(--fp-text-brand)'
            : 'type-body-s border-transparent text-(--fp-text-secondary)'
        "
        @click="selectTab(item.name)"
      >
        {{ item.label }}
      </button>
    </div>

    <!-- main에 다른 role을 주면 본문 랜드마크가 사라지므로 탭 패널은 안쪽 div에 둔다 -->
    <div
      id="facility-tabpanel"
      role="tabpanel"
      :aria-labelledby="`facility-tab-${tab}`"
      class="flex flex-1 flex-col"
    >
      <template v-if="tab === 'slots'">
        <!-- 한 줄 가로 스크롤. 누르는 영역은 44px, 보이는 칩은 36px -->
        <nav
          aria-label="날짜"
          class="mt-(--fp-space-16) shrink-0 overflow-x-auto [scrollbar-width:none]"
        >
          <ul class="flex w-max gap-(--fp-space-8) px-(--fp-space-20)">
            <li v-for="date in dates" :key="date">
              <button
                type="button"
                :aria-pressed="date === selectedDate"
                class="chip-target flex h-[44px] cursor-pointer items-center"
                @click="selectDate(date)"
              >
                <span
                  class="chip type-body-s-strong"
                  :class="{ 'chip-selected': date === selectedDate }"
                >
                  {{ formatDateChip(date) }}
                </span>
              </button>
            </li>
          </ul>
        </nav>

        <div
          class="flex min-h-[44px] items-center justify-between gap-(--fp-space-12) px-(--fp-space-20)"
        >
          <p
            ref="slotListHeading"
            tabindex="-1"
            class="type-caption-strong min-w-0 flex-1 wrap-anywhere break-keep text-(--fp-text-secondary) outline-none"
          >
            {{ listHeading }}
          </p>
          <!-- 코트가 2개 이상일 때만. 네이티브 select를 글자처럼 보이게 겹쳐 둔다 -->
          <label
            v-if="spaces.length > 1 && selectedSpace"
            class="space-select type-caption-strong relative flex min-h-[44px] max-w-1/2 min-w-0 items-center text-(--fp-text-brand)"
          >
            <!-- 긴 코트 이름은 줄인다. 전체 이름은 열리는 목록에 보인다 -->
            <span class="flex min-w-0" aria-hidden="true">
              <span class="truncate">{{ selectedSpace.name }}</span>
              <span class="shrink-0">&nbsp;▾</span>
            </span>
            <select
              class="absolute inset-0 cursor-pointer opacity-0"
              aria-label="코트"
              :value="selectedSpace.spaceId"
              @change="selectSpace"
            >
              <option v-for="space in spaces" :key="space.spaceId" :value="space.spaceId">
                {{ space.name }}
              </option>
            </select>
          </label>
        </div>

        <div
          v-if="!slots && slotError"
          class="flex flex-1 items-center justify-center p-(--fp-space-20)"
        >
          <p role="alert" class="type-body-s text-center break-keep text-(--fp-text-primary)">
            {{ slotError.message }}
          </p>
        </div>

        <div
          v-else-if="slots && slots.length === 0"
          class="flex flex-1 items-center justify-center py-(--fp-space-40)"
        >
          <EmptyState
            icon="calendar"
            title="이 날은 예약할 수 있는 시간이 없어요"
            description="다른 날짜를 골라 보세요"
          />
        </div>

        <ul
          v-else-if="slots"
          class="mt-(--fp-space-4) flex flex-col gap-(--fp-space-16) px-(--fp-space-20) pb-(--fp-space-20)"
        >
          <li v-for="slot in slots" :id="`facility-slot-${slot.slotId}`" :key="slot.slotId">
            <SlotCard
              :item="slot"
              :loading="isSlotBusy(slot.slotId)"
              @reserve="onReserve"
              @waitlist="onWaitlist"
            />
          </li>
        </ul>

        <div class="px-(--fp-space-20) pb-(--fp-space-20)">
          <RouterLink
            :to="{ name: 'facility-rules', params: { facilityId } }"
            class="focus-ring type-body-s flex min-h-[44px] items-center justify-center rounded-(--fp-radius-md) border border-(--fp-border-default) bg-(--fp-bg-default) px-(--fp-space-16) py-(--fp-space-12) text-center break-keep text-(--fp-text-secondary)"
          >
            <span>
              취소·환불 규정이 궁금하세요?
              <span class="type-body-s-strong whitespace-nowrap text-(--fp-text-brand)">
                물어보기 <span aria-hidden="true">›</span>
              </span>
            </span>
          </RouterLink>
        </div>
      </template>

      <FacilityInfoPanel v-else-if="tab === 'info'" :facility="facility" />
    </div>

    <SlotFullSheet
      v-if="slotFull"
      v-model:open="isSlotFullSheetOpen"
      :item="slotFull.slot"
      :waiting-count="slotFull.waitingCount"
      :description="slotFull.message"
      @register="onSlotFullRegister"
    />
  </main>

  <!-- 상세를 불러오는 중. 보이는 로딩 표시는 두지 않는다 (SearchView와 같음) -->
  <main v-else class="flex flex-1 flex-col" aria-busy="true" />
</template>

<style scoped>
.focus-ring:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.chip {
  display: flex;
  align-items: center;
  height: 36px;
  padding-inline: var(--fp-space-16);
  border: 1px solid var(--fp-border-strong);
  border-radius: var(--fp-radius-full);
  background: var(--fp-bg-default);
  color: var(--fp-text-secondary);
  white-space: nowrap;
}

/* 줄이 overflow-x-auto라 누르는 영역 밖의 포커스 테두리는 잘린다. 보이는 칩 둘레에 그린다 */
.chip-target:focus-visible {
  outline: none;
}

.chip-target:focus-visible .chip {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}

.chip-selected {
  border-color: var(--fp-brand-primary);
  background: var(--fp-brand-primary);
  color: var(--fp-text-inverse);
}

/* select는 투명하게 겹쳐 있으므로 포커스 테두리는 보이는 글자 둘레에 그린다 */
.space-select:has(select:focus-visible) {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
  border-radius: var(--fp-radius-sm);
}
</style>
