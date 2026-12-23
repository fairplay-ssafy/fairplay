<script setup lang="ts">
import { onUnmounted, ref } from 'vue'

import { getServerTimeOffsetMs } from '@/api/client'
import {
  ApiError,
  type FacilitySlot,
  type FacilitySummary,
  type Notification,
  type ReservationStatus,
} from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import type { IconName } from '@/components/common/AppIcon.vue'
import AppInput from '@/components/common/AppInput.vue'
import BottomSheet from '@/components/common/BottomSheet.vue'
import ConfirmModal from '@/components/common/ConfirmModal.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import FacilityCard from '@/components/common/FacilityCard.vue'
import FacilityPhoto from '@/components/common/FacilityPhoto.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import NotificationItem from '@/components/common/NotificationItem.vue'
import QueueBadge from '@/components/common/QueueBadge.vue'
import SlotCard from '@/components/common/SlotCard.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import { useCountdown } from '@/composables/useCountdown'
import { usePolling } from '@/composables/usePolling'
import { useToastStore } from '@/stores/useToastStore'

const timerSamples = [582_000, 48_000, 0]
const statuses: ReservationStatus[] = ['HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED']
const variants = ['primary', 'secondary', 'ghost', 'danger'] as const
const sizes = ['large', 'medium'] as const

const notificationSamples = ref<Notification[]>(
  (
    [
      ['OFFERED', '자리가 잡혀 있어요', ' · 10분 안에 결제하세요', false],
      ['OFFER_EXPIRED', '결제 기한이 지나 자리가 다음 순서로 넘어가요', '', false],
      ['HANDED_OVER', '다음 대기자에게 넘어갔어요', '', true],
      ['REFUNDED', '결제 기한이 지나 자동으로 환불했어요', ' · 6,000원', true],
    ] as const
  ).map(([type, title, detail, read], index) => ({
    notificationId: index + 1,
    type,
    title,
    body: `응봉공원 테니스장 · 12/5 (토) 20:00${detail}`,
    // 짝수 번째는 예약이 있는 알림이라 읽은 뒤에도 눌린다(open)
    reservationId: index % 2 === 0 ? null : index + 1,
    read,
    createdAt: '2026-12-05T18:16:30+09:00',
  })),
)

function afterSeconds(seconds: number): string {
  return new Date(Date.now() + getServerTimeOffsetMs() + seconds * 1000).toISOString()
}
// 1분 경계와 만료를 이어서 볼 수 있게 65초로 시작한다
const expiresAt = ref<string | null>(afterSeconds(65))
const expireCount = ref(0)
const { remainingMs, label } = useCountdown(expiresAt, {
  onExpire: () => {
    expireCount.value += 1
  },
})

// 가짜 조회. 겹침과 늦은 응답을 볼 수 있게 느린 응답(5초)을 주기(3초)보다 길게 둔다
const isPollingEnabled = ref(true)
const isPollingSlow = ref(false)
const isPollingFailing = ref(false)
const requestCount = ref(0)
const inFlightCount = ref(0)

async function fetchSample(): Promise<string> {
  requestCount.value += 1
  inFlightCount.value += 1
  const number = requestCount.value
  const willReject = isPollingFailing.value
  await new Promise((resolve) => setTimeout(resolve, isPollingSlow.value ? 5000 : 300))
  inFlightCount.value -= 1
  if (willReject) throw sampleError
  return `${number}번째 조회`
}

const {
  data: pollingData,
  error: pollingError,
  refresh: refreshPolling,
} = usePolling(fetchSample, 3000, { enabled: isPollingEnabled })

const clickCount = ref(0)
const isSubmitting = ref(false)
let submitTimer: ReturnType<typeof setTimeout> | undefined

function submit(): void {
  clickCount.value += 1
  isSubmitting.value = true
  submitTimer = setTimeout(() => {
    isSubmitting.value = false
  }, 1500)
}

// AppInput: 기본 · 도움말 · 도움말 오류 색 · 서버 오류 (문구는 Figma AUTH-b·d 그대로)
const inputEmail = ref('')
const inputPassword = ref('')
const inputPasswordInvalid = ref('abc')
const inputDuplicate = ref('minsu@example.com')

const toast = useToastStore()
const sampleError = new ApiError(
  409,
  'DAILY_LIMIT_EXCEEDED',
  '같은 날 예약은 1건만 할 수 있어요',
  null,
)

// 빈자리 있음 / 마감·대기 / 둘 다 0 / 긴 이름·여러 종목. 사진은 있음 / 로드 실패 / 나머지는 없음
const facilityBase = { lat: 37.5, lng: 127.03, distanceKm: 1.2, favorite: false, imageUrl: null }
const facilitySamples: FacilitySummary[] = [
  {
    ...facilityBase,
    facilityId: 1,
    name: '구립 역삼 풋살장',
    imageUrl: '/images/facility/S210401100008601453.jpg',
    areaName: '강남구',
    sports: ['풋살장'],
    availableSlotCount: 1,
    waitingCount: 0,
  },
  {
    ...facilityBase,
    facilityId: 2,
    name: '구립 삼성 체육공원',
    imageUrl: '/images/facility/missing.jpg',
    areaName: '강남구',
    sports: ['풋살장'],
    availableSlotCount: 0,
    waitingCount: 2,
  },
  {
    ...facilityBase,
    facilityId: 3,
    name: '도곡 체육센터',
    areaName: '강남구',
    sports: ['수영장'],
    availableSlotCount: 0,
    waitingCount: 0,
  },
  {
    ...facilityBase,
    facilityId: 4,
    name: '서울특별시립뚝섬한강공원다목적체육시설테니스장',
    areaName: '광진구',
    sports: ['테니스장', '풋살장', '배드민턴장'],
    availableSlotCount: 12,
    waitingCount: 3,
  },
]

// SlotCard: 5종 + 무료 예약 가능 · 순번 1번(앞사람 없음) · 순번 없는 대기(OFFERED) · 자정에 끝나는 슬롯
const slotBase = {
  price: 6000,
  waitingCount: 0,
  myReservationId: null,
  myWaitlistId: null,
  myRank: null,
  myAhead: null,
}
const slotSamples: FacilitySlot[] = [
  {
    ...slotBase,
    slotId: 1,
    startAt: '2026-12-05T17:00:00+09:00',
    endAt: '2026-12-05T19:00:00+09:00',
    state: 'AVAILABLE',
  },
  {
    ...slotBase,
    slotId: 2,
    startAt: '2026-12-05T17:00:00+09:00',
    endAt: '2026-12-05T19:00:00+09:00',
    price: 0,
    state: 'AVAILABLE',
  },
  {
    ...slotBase,
    slotId: 3,
    startAt: '2026-12-05T19:00:00+09:00',
    endAt: '2026-12-05T21:00:00+09:00',
    state: 'FULL',
    waitingCount: 3,
  },
  {
    ...slotBase,
    slotId: 4,
    startAt: '2026-12-05T07:00:00+09:00',
    endAt: '2026-12-05T09:00:00+09:00',
    state: 'PAST',
  },
  {
    ...slotBase,
    slotId: 5,
    startAt: '2026-12-05T19:00:00+09:00',
    endAt: '2026-12-05T21:00:00+09:00',
    state: 'MY_RESERVATION',
    myReservationId: 1,
  },
  {
    ...slotBase,
    slotId: 6,
    startAt: '2026-12-05T21:00:00+09:00',
    endAt: '2026-12-05T23:00:00+09:00',
    state: 'MY_WAITLIST',
    waitingCount: 4,
    myWaitlistId: 77,
    myRank: 4,
    myAhead: 3,
  },
  {
    ...slotBase,
    slotId: 7,
    startAt: '2026-12-05T21:00:00+09:00',
    endAt: '2026-12-05T23:00:00+09:00',
    state: 'MY_WAITLIST',
    waitingCount: 1,
    myWaitlistId: 78,
    myRank: 1,
    myAhead: 0,
  },
  {
    ...slotBase,
    slotId: 8,
    startAt: '2026-12-05T22:00:00+09:00',
    endAt: '2026-12-06T00:00:00+09:00',
    state: 'MY_WAITLIST',
    myWaitlistId: 79,
  },
]
const slotEventLog = ref('')

// 문구는 Figma Design 그대로다
const modals = [
  {
    title: '예약을 취소할까요?',
    description: '취소한 자리는 대기 1순위에게 넘어가요.\n이용료는 결제한 수단으로 환불돼요.',
    confirmLabel: '예약 취소',
  },
  {
    title: '임시 예약을 포기할까요?',
    description: '포기하면 자리와 오늘 예약 한도가 바로 돌아가요.',
    cancelLabel: '계속 결제하기',
    confirmLabel: '포기하기',
  },
  {
    title: '대기를 취소할까요?',
    description: '지금 순번(2번)이 사라지고,\n다시 등록하면 맨 뒤로 가요.',
    confirmLabel: '대기 취소',
  },
  {
    title: '로그아웃할까요?',
    description: '결제 대기 중인 예약과 대기 순번은\n그대로 유지돼요.',
    cancelLabel: '취소',
    confirmLabel: '로그아웃',
  },
]
const modal = ref(modals[0]!)
const isModalOpen = ref(false)
const isSheetOpen = ref(false)
const isTaggedSheetOpen = ref(false)
const isRequesting = ref(false)
const willFail = ref(false)
const confirmCount = ref(0)
let requestTimer: ReturnType<typeof setTimeout> | undefined

function openModal(sample: (typeof modals)[number], fail = false): void {
  modal.value = sample
  willFail.value = fail
  isModalOpen.value = true
}

/** 화면이 할 일과 같다: 성공하면 닫고, 실패하면 열어 둔 채 오류 토스트를 띄운다 */
function confirm(): void {
  confirmCount.value += 1
  isRequesting.value = true
  requestTimer = setTimeout(() => {
    isRequesting.value = false
    if (willFail.value) toast.error(sampleError.message)
    else isModalOpen.value = false
  }, 1500)
}

function switchToModal(): void {
  isSheetOpen.value = false
  openModal(modals[0]!)
}

const emptyStates: { icon: IconName; title: string; description: string; action?: string }[] = [
  {
    icon: 'calendar',
    title: '아직 예약이 없어요',
    description: '홈에서 시설을 찾아 시간을 골라 보세요',
    action: '시설 찾아보기',
  },
  {
    icon: 'clock',
    title: '대기 중인 시간이 없어요',
    description: '마감된 시간에 [대기 등록]을 누르면 순서대로 자리를 받을 수 있어요',
    action: '시설 찾아보기',
  },
  {
    icon: 'bell',
    title: '아직 알림이 없어요',
    description: '대기한 자리가 잡히거나 결제·환불 결과가 나오면 여기서 알려 드려요',
  },
]

onUnmounted(() => {
  clearTimeout(submitTimer)
  clearTimeout(requestTimer)
})
</script>

<template>
  <NavHeader title="공통 컴포넌트" />
  <main class="flex flex-col gap-(--fp-space-12) py-(--fp-space-12)">
    <section class="preview-section">
      <h2 class="type-title-s">TimerChip</h2>
      <div v-for="ms in timerSamples" :key="ms" class="preview-row">
        <TimerChip :remaining-ms="ms" />
        <TimerChip :remaining-ms="ms" compact />
      </div>
      <h3 class="type-caption-strong">실시간 (65초)</h3>
      <p class="type-display-timer" data-testid="live-label">
        <span class="tabular-nums">{{ label }}</span>
      </p>
      <div class="preview-row" data-testid="live-chips">
        <TimerChip :remaining-ms="remainingMs" />
        <TimerChip :remaining-ms="remainingMs" compact />
      </div>
      <div class="preview-row">
        <AppButton variant="ghost" size="medium" @click="expiresAt = afterSeconds(65)">
          다시 시작
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="expiresAt = afterSeconds(3)">
          3초
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="expiresAt = afterSeconds(-60)">
          지난 기한
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="expiresAt = null">기한 없음</AppButton>
      </div>
      <p class="type-body-s">
        onExpire 횟수 <span data-testid="expire-count">{{ expireCount }}</span>
      </p>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">usePolling (3초)</h2>
      <p class="type-body-s">
        요청 횟수 <span data-testid="polling-requests">{{ requestCount }}</span>
      </p>
      <p class="type-body-s">
        진행 중 <span data-testid="polling-in-flight">{{ inFlightCount }}</span>
      </p>
      <p class="type-body-s">
        data: <span data-testid="polling-data">{{ pollingData ?? '없음' }}</span>
      </p>
      <p class="type-body-s">
        error: <span data-testid="polling-error">{{ pollingError?.message ?? '없음' }}</span>
      </p>
      <div class="preview-row">
        <AppButton variant="ghost" size="medium" @click="refreshPolling">즉시 조회</AppButton>
        <AppButton variant="ghost" size="medium" @click="isPollingEnabled = !isPollingEnabled">
          enabled {{ isPollingEnabled ? '끄기' : '켜기' }}
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="isPollingSlow = !isPollingSlow">
          느린 응답 {{ isPollingSlow ? '끄기' : '켜기' }}
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="isPollingFailing = !isPollingFailing">
          실패 {{ isPollingFailing ? '끄기' : '켜기' }}
        </AppButton>
      </div>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">QueueBadge</h2>
      <QueueBadge status="WAITING" :rank="1" :ahead="0" />
      <QueueBadge status="WAITING" :rank="2" :ahead="1" />
      <QueueBadge status="WAITING" :rank="12" :ahead="11" />
      <QueueBadge status="OFFERED" />
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">StatusBadge</h2>
      <div class="preview-row">
        <StatusBadge v-for="status in statuses" :key="status" :status="status" />
      </div>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">AppButton</h2>
      <template v-for="size in sizes" :key="size">
        <template v-for="variant in variants" :key="variant">
          <h3 class="type-caption-strong">{{ variant }} · {{ size }}</h3>
          <div class="preview-row" :data-testid="`${variant}-${size}`">
            <AppButton :variant="variant" :size="size">기본</AppButton>
            <AppButton :variant="variant" :size="size" disabled>기본</AppButton>
            <AppButton :variant="variant" :size="size" loading>기본</AppButton>
          </div>
        </template>
      </template>

      <h3 class="type-caption-strong">누르면 1.5초 로딩</h3>
      <AppButton class="w-full" :loading="isSubmitting" data-testid="submit" @click="submit">
        결제하기
      </AppButton>
      <p class="type-body-s">
        클릭 횟수 <span data-testid="click-count">{{ clickCount }}</span>
      </p>

      <h3 class="type-caption-strong">링크 · 비활성 링크</h3>
      <div class="preview-row">
        <AppButton size="medium" :to="{ name: 'search' }" data-testid="link">시설 찾기</AppButton>
        <AppButton size="medium" :to="{ name: 'search' }" disabled data-testid="link-disabled">
          시설 찾기
        </AppButton>
        <AppButton size="medium" :to="{ name: 'search' }" loading data-testid="link-loading">
          시설 찾기
        </AppButton>
      </div>

      <h3 class="type-caption-strong">앱 밖 링크 (href) · 비활성</h3>
      <div class="preview-row">
        <AppButton
          variant="secondary"
          size="medium"
          href="https://map.kakao.com/link/to/구립%20역삼%20풋살장,37.5,127.03"
          target="_blank"
          rel="noopener noreferrer"
          data-testid="href"
        >
          길찾기<span class="sr-only">(새 창)</span>
        </AppButton>
        <AppButton variant="secondary" size="medium" href="tel:0200000000" data-testid="href-tel">
          전화 02-000-0000
        </AppButton>
        <AppButton
          variant="secondary"
          size="medium"
          href="tel:0200000000"
          disabled
          data-testid="href-disabled"
        >
          전화 02-000-0000
        </AppButton>
      </div>

      <h3 class="type-caption-strong">긴 글자</h3>
      <AppButton class="w-full">
        올림픽공원 실내 배드민턴장 3번 코트 대기 신청하고 순번 확인하기
      </AppButton>

      <h3 class="type-caption-strong">나란히 두 개</h3>
      <div class="flex w-full gap-(--fp-space-8)" data-testid="pair">
        <AppButton class="flex-1" variant="ghost">취소</AppButton>
        <AppButton class="flex-1">결제하기</AppButton>
      </div>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">AppInput</h2>
      <AppInput
        v-model="inputEmail"
        class="w-full"
        label="이메일"
        type="email"
        autocomplete="off"
      />
      <AppInput
        v-model="inputPassword"
        class="w-full"
        label="비밀번호"
        type="password"
        autocomplete="off"
        hint="8자 이상, 영문과 숫자를 섞어 주세요"
      />
      <AppInput
        v-model="inputPasswordInvalid"
        class="w-full"
        label="비밀번호 (규칙 위반)"
        type="password"
        autocomplete="off"
        hint="8자 이상, 영문과 숫자를 섞어 주세요"
        hint-tone="danger"
      />
      <AppInput
        v-model="inputDuplicate"
        class="w-full"
        label="이메일 (서버 오류)"
        type="email"
        autocomplete="off"
        error="이미 가입된 이메일이에요. 로그인해 주세요"
      />
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">AppToast</h2>
      <div class="preview-row">
        <AppButton
          variant="ghost"
          size="medium"
          @click="toast.success('대기 등록했어요. 내 순번은 4번이에요')"
        >
          성공 토스트
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="toast.error(sampleError.message)">
          오류 토스트
        </AppButton>
      </div>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">ConfirmModal</h2>
      <div class="preview-row">
        <AppButton
          v-for="sample in modals"
          :key="sample.title"
          variant="ghost"
          size="medium"
          @click="openModal(sample)"
        >
          {{ sample.confirmLabel }} 모달
        </AppButton>
        <AppButton variant="ghost" size="medium" @click="openModal(modals[0]!, true)">
          요청이 실패하는 모달
        </AppButton>
      </div>
      <p class="type-body-s">
        confirm 횟수 <span data-testid="confirm-count">{{ confirmCount }}</span>
      </p>
      <ConfirmModal
        v-model:open="isModalOpen"
        v-bind="modal"
        :loading="isRequesting"
        @confirm="confirm"
      />
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">BottomSheet</h2>
      <AppButton variant="ghost" size="medium" @click="isSheetOpen = true">시트 열기</AppButton>
      <AppButton variant="ghost" size="medium" @click="isTaggedSheetOpen = true">
        태그 있는 시트 열기
      </AppButton>
      <BottomSheet
        v-model:open="isTaggedSheetOpen"
        title="테스트 결제창"
        tag="시연용"
        description="실제 돈은 나가지 않아요. 결제 결과를 골라 주세요"
      >
        <template #actions>
          <AppButton class="w-full" @click="isTaggedSheetOpen = false">
            이 결과로 결제하기
          </AppButton>
        </template>
      </BottomSheet>
      <BottomSheet
        v-model:open="isSheetOpen"
        title="한발 늦었어요"
        description="자리가 마감됐어요. 대기 등록할 수 있어요"
      >
        <dl
          class="type-body-s grid grid-cols-[auto_1fr] gap-y-(--fp-space-8) rounded-(--fp-radius-lg) border border-(--fp-border-default) p-(--fp-space-20)"
        >
          <dt class="text-(--fp-text-secondary)">시간</dt>
          <dd class="text-right">12/5 (금) 17:00 – 19:00</dd>
          <dt class="text-(--fp-text-secondary)">지금 대기</dt>
          <dd class="text-right">0명 → 등록하면 1번</dd>
        </dl>
        <template #actions>
          <AppButton class="w-full" @click="isSheetOpen = false">대기 등록하기</AppButton>
          <AppButton class="w-full" variant="ghost" @click="isSheetOpen = false">
            다른 시간 보기
          </AppButton>
          <!-- 아래 셋은 시안에 없는 확인용 버튼이다 -->
          <AppButton class="w-full" variant="ghost" @click="switchToModal">
            [확인용] 닫고 모달로 바꾸기
          </AppButton>
          <AppButton class="w-full" variant="ghost" @click="openModal(modals[0]!)">
            [확인용] 위에 모달 겹치기
          </AppButton>
          <AppButton class="w-full" variant="ghost" :to="{ name: 'home' }">
            [확인용] 연 채로 홈으로 이동
          </AppButton>
        </template>
      </BottomSheet>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">NotificationItem</h2>
      <NotificationItem
        v-for="item in notificationSamples"
        :key="item.notificationId"
        :item="item"
        @read="item.read = true"
        @open="item.read = true"
      />
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">FacilityPhoto (사진 없음: 종목 그림)</h2>
      <ul class="flex w-full flex-wrap gap-(--fp-space-12)">
        <li
          v-for="sport in [
            '테니스장',
            '풋살장',
            '배드민턴장',
            '수영장',
            '야구장',
            '농구장',
            '배구장',
            '탁구장',
            '파크골프장',
            '체육관',
          ]"
          :key="sport"
        >
          <FacilityPhoto :image-url="null" :sports="[sport]" class="size-[64px]" />
          <p class="type-caption text-(--fp-text-secondary)">{{ sport }}</p>
        </li>
      </ul>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">FacilityCard</h2>
      <ul class="flex w-full flex-col gap-(--fp-space-12)">
        <li v-for="item in facilitySamples" :key="item.facilityId">
          <FacilityCard
            :item="item"
            :to="{ name: 'facility-detail', params: { facilityId: item.facilityId } }"
          />
        </li>
      </ul>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">SlotCard</h2>
      <ul class="flex w-full flex-col gap-(--fp-space-16)">
        <li v-for="slot in slotSamples" :key="slot.slotId">
          <SlotCard
            :item="slot"
            @reserve="slotEventLog = `reserve ${slot.slotId}`"
            @waitlist="slotEventLog = `waitlist ${slot.slotId}`"
          />
        </li>
        <li>
          <SlotCard :item="slotSamples[0]!" loading />
        </li>
      </ul>
      <p class="type-body-s">
        마지막 이벤트 <span data-testid="slot-event">{{ slotEventLog || '없음' }}</span>
      </p>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">EmptyState</h2>
      <EmptyState
        v-for="{ action, ...sample } in emptyStates"
        :key="sample.icon"
        class="w-full"
        v-bind="sample"
      >
        <AppButton v-if="action" variant="secondary" size="medium" :to="{ name: 'search' }">
          {{ action }}
        </AppButton>
      </EmptyState>
    </section>
  </main>
</template>

<style scoped>
.preview-section {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--fp-space-12);
  padding: var(--fp-space-20);
  background: var(--fp-bg-default);
}

.preview-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--fp-space-8);
}
</style>
