<script setup lang="ts">
import { computed } from 'vue'

import type { FacilityDetailResponse } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import { formatDotDate, formatPrice } from '@/utils/format'

/**
 * 시설 정보 탭 (Figma Design FACILITY c). 상세 응답을 그대로 보여 주고, 값이 없는 행·섹션은 숨긴다.
 * 이용료는 1시간 요금 원문, [전화]는 번호 하나일 때만 (adr/39-facility-info-raw-fees-and-phone.md)
 */
const { facility } = defineProps<{ facility: FacilityDetailResponse }>()

/** 아는 값을 앞에 이 순서로, 모르는 값은 처음 나온 순서대로 뒤에 둔다 */
const SEASON_ORDER = ['하절기', '동절기']
const DAY_TYPE_ORDER = ['평일', '주말·공휴일']

/** 번호 하나 형식(02-123-4567, 010-1234-5678, 1588-1234 …)일 때만 [전화] 버튼을 만든다 */
const SINGLE_PHONE = /^(0\d{1,2}|1\d{3})-?\d{3,4}-?\d{4}$/
const SEOUL_RESERVATION_HOST = 'yeyak.seoul.go.kr'

function orderBy(values: string[], known: string[]): string[] {
  const unique = [...new Set(values)]
  const rank = (value: string): number => {
    const index = known.indexOf(value)
    return index === -1 ? known.length : index
  }
  // sort는 안정 정렬이라 모르는 값끼리는 처음 나온 순서를 유지한다
  return unique.sort((a, b) => rank(a) - rank(b))
}

/** open·close가 모두 있는 항목만 쓴다 */
const hours = computed(() => (facility.info.hours ?? []).filter((item) => item.open && item.close))
const seasons = computed(() =>
  orderBy(
    hours.value.map((item) => item.season),
    SEASON_ORDER,
  ),
)
const dayTypes = computed(() =>
  orderBy(
    hours.value.map((item) => item.dayType),
    DAY_TYPE_ORDER,
  ),
)

function hoursCell(season: string, dayType: string): string | null {
  const item = hours.value.find((entry) => entry.season === season && entry.dayType === dayType)
  return item ? `${item.open} – ${item.close}` : null
}

const fees = computed(() => facility.info.fees ?? [])
const feeNote = computed(() => facility.info.feeNote?.trim() || null)
const hasFeeSection = computed(() => fees.value.length > 0 || feeNote.value !== null)

/** `테니스장 2면`. 종목이 여럿이면 `테니스장 2면, 풋살장 1면` */
const courtSummary = computed(() => {
  const counts = new Map<string, number>()
  for (const space of facility.spaces) {
    counts.set(space.sport, (counts.get(space.sport) ?? 0) + 1)
  }
  return [...counts].map(([sport, count]) => `${sport} ${count}면`).join(', ')
})
const facilityStatus = computed(() => facility.info.facilityStatus?.trim() || null)

const reservationOpen = computed(() => facility.info.reservationOpen?.trim() || null)
const targetInfo = computed(() => facility.targetInfo?.trim() || null)

const directionsUrl = computed(
  () =>
    `https://map.kakao.com/link/to/${encodeURIComponent(facility.name)},${facility.lat},${facility.lng}`,
)

const phone = computed(() => facility.phone?.trim() ?? '')
const isSinglePhone = computed(() => SINGLE_PHONE.test(phone.value))
const telHref = computed(() => `tel:${phone.value.replace(/\D/g, '')}`)
/** 번호 하나 형식이 아니지만 숫자가 있으면 글자로만 보여 준다. 숫자가 없으면("***" 등) 숨긴다 */
const phoneText = computed(() =>
  !isSinglePhone.value && /\d/.test(phone.value) ? phone.value : null,
)

/** http(s) 주소일 때만. 서울시 공공서비스예약이면 Design 문구, 아니면 "원문 보기" */
const source = computed(() => {
  if (!facility.sourceUrl) return null
  try {
    const url = new URL(facility.sourceUrl)
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return null
    return {
      href: url.href,
      label:
        url.hostname === SEOUL_RESERVATION_HOST
          ? '서울시 공공서비스예약에서 원문 보기 ›'
          : '원문 보기 ›',
    }
  } catch {
    return null
  }
})
</script>

<template>
  <div
    class="flex flex-col gap-(--fp-space-12) px-(--fp-space-20) pt-(--fp-space-20) pb-(--fp-space-24)"
  >
    <section v-if="seasons.length > 0 && dayTypes.length > 0" class="info-card">
      <h3 id="facility-info-hours" class="type-body-m-strong text-(--fp-text-primary)">
        운영 시간
      </h3>
      <div
        class="mt-(--fp-space-12) rounded-(--fp-radius-lg) border border-(--fp-border-default) px-(--fp-space-12) py-(--fp-space-4)"
      >
        <table
          class="type-caption w-full table-fixed text-left text-(--fp-text-secondary)"
          aria-labelledby="facility-info-hours"
        >
          <thead>
            <tr>
              <td class="py-(--fp-space-8)"></td>
              <th
                v-for="dayType in dayTypes"
                :key="dayType"
                scope="col"
                class="py-(--fp-space-8) pl-(--fp-space-4) font-normal break-keep"
              >
                {{ dayType }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="season in seasons" :key="season">
              <th scope="row" class="py-(--fp-space-8) font-normal break-keep">{{ season }}</th>
              <td
                v-for="dayType in dayTypes"
                :key="dayType"
                class="py-(--fp-space-8) pl-(--fp-space-4)"
              >
                <template v-if="hoursCell(season, dayType)">
                  {{ hoursCell(season, dayType) }}
                </template>
                <template v-else>
                  <span aria-hidden="true">–</span>
                  <span class="sr-only">정보 없음</span>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section v-if="hasFeeSection" class="info-card">
      <h3 class="type-body-m-strong text-(--fp-text-primary)">이용료</h3>
      <dl v-if="fees.length > 0" class="mt-(--fp-space-12) flex flex-col gap-(--fp-space-12)">
        <div v-for="(fee, index) in fees" :key="index" class="flex gap-(--fp-space-12)">
          <dt class="type-body-s shrink-0 text-(--fp-text-primary)">{{ fee.label }}</dt>
          <dd
            class="type-body-s min-w-0 flex-1 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
          >
            {{ formatPrice(fee.amount) }}
          </dd>
        </div>
      </dl>
      <p
        v-if="feeNote"
        class="type-caption mt-(--fp-space-12) wrap-anywhere break-keep text-(--fp-text-secondary)"
      >
        {{ feeNote }}
      </p>
    </section>

    <section v-if="courtSummary || facilityStatus" class="info-card">
      <h3 class="type-body-m-strong text-(--fp-text-primary)">시설</h3>
      <dl class="mt-(--fp-space-12) flex flex-col gap-(--fp-space-12)">
        <div v-if="courtSummary" class="flex gap-(--fp-space-12)">
          <dt class="type-body-s shrink-0 text-(--fp-text-primary)">코트</dt>
          <dd
            class="type-body-s min-w-0 flex-1 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
          >
            {{ courtSummary }}
          </dd>
        </div>
        <div v-if="facilityStatus" class="flex gap-(--fp-space-12)">
          <dt class="type-body-s shrink-0 text-(--fp-text-primary)">시설 현황</dt>
          <dd
            class="type-body-s min-w-0 flex-1 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
          >
            {{ facilityStatus }}
          </dd>
        </div>
      </dl>
    </section>

    <section class="info-card">
      <h3 class="type-body-m-strong text-(--fp-text-primary)">예약 안내</h3>
      <dl class="mt-(--fp-space-12) flex flex-col gap-(--fp-space-12)">
        <div v-if="reservationOpen" class="flex gap-(--fp-space-12)">
          <dt class="type-body-s shrink-0 text-(--fp-text-primary)">예약 오픈</dt>
          <dd
            class="type-body-s min-w-0 flex-1 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
          >
            {{ reservationOpen }}
          </dd>
        </div>
        <div v-if="targetInfo" class="flex gap-(--fp-space-12)">
          <dt class="type-body-s shrink-0 text-(--fp-text-primary)">이용 대상</dt>
          <dd
            class="type-body-s min-w-0 flex-1 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
          >
            {{ targetInfo }}
          </dd>
        </div>
        <div class="flex gap-(--fp-space-12)">
          <dt class="type-body-s shrink-0 text-(--fp-text-primary)">취소 마감</dt>
          <dd
            class="type-body-s min-w-0 flex-1 text-right wrap-anywhere break-keep text-(--fp-text-primary)"
          >
            이용 {{ facility.cancelPolicy.hoursBefore }}시간 전
          </dd>
        </div>
      </dl>
    </section>

    <section class="info-card">
      <h3 class="type-body-m-strong text-(--fp-text-primary)">위치 · 문의</h3>
      <p class="type-body-s mt-(--fp-space-12) wrap-anywhere break-keep text-(--fp-text-primary)">
        {{ facility.displayAddress }}
      </p>
      <p
        v-if="phoneText"
        class="type-body-s mt-(--fp-space-4) wrap-anywhere break-keep text-(--fp-text-primary)"
      >
        문의 {{ phoneText }}
      </p>
      <div class="info-actions mt-(--fp-space-16) flex gap-(--fp-space-8)">
        <AppButton
          class="flex-1"
          variant="secondary"
          size="medium"
          :href="directionsUrl"
          target="_blank"
          rel="noopener noreferrer"
        >
          길찾기<span class="sr-only">(새 창)</span>
        </AppButton>
        <AppButton
          v-if="isSinglePhone"
          class="flex-1"
          variant="secondary"
          size="medium"
          :href="telHref"
        >
          <!-- 버튼 안이 flex라 글자 사이 공백이 사라지지 않게 한 덩어리로 감싼다 -->
          <span
            >전화 <span class="whitespace-nowrap">{{ phone }}</span></span
          >
        </AppButton>
      </div>
    </section>

    <p v-if="source" class="text-center">
      <a
        :href="source.href"
        target="_blank"
        rel="noopener noreferrer"
        class="source-link type-caption inline-flex min-h-[44px] items-center break-keep text-(--fp-text-brand)"
      >
        {{ source.label }}<span class="sr-only">(새 창)</span>
      </a>
    </p>

    <p class="type-caption wrap-anywhere break-keep text-(--fp-text-secondary)">
      정보 출처: 서울 열린데이터광장<template v-if="facility.sourceUpdatedAt">
        · 기준일 {{ formatDotDate(facility.sourceUpdatedAt) }}</template
      >
    </p>
  </div>
</template>

<style scoped>
.info-card {
  padding: var(--fp-space-16);
  border: 1px solid var(--fp-border-default);
  border-radius: var(--fp-radius-lg);
  background: var(--fp-bg-default);
}

/* 보이는 버튼은 40px(Medium)이고, 누르는 영역은 위아래로 2px씩 넓혀 44px로 맞춘다 (SlotCard와 같음) */
.info-actions :deep(.app-button)::before {
  content: '';
  position: absolute;
  inset: -2px 0;
}

.info-actions :deep(.app-button):focus-visible,
.source-link:focus-visible {
  outline: 2px solid var(--fp-border-brand);
  outline-offset: 2px;
}
</style>
