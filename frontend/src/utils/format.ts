/**
 * 날짜·금액·이름 표시 함수. 서버 시각(ISO-8601, +09:00)을 서울 시간으로 보여 주기만 한다.
 * 기한·만료 비교는 여기서 하지 않는다 (서버 응답의 cancellable, status를 따른다).
 */

const SEOUL_DATE_TIME = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  month: 'numeric',
  day: 'numeric',
  weekday: 'short',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})

interface SeoulParts {
  month: string
  day: string
  weekday: string
  time: string
}

function toSeoulParts(iso: string): SeoulParts {
  const parts = SEOUL_DATE_TIME.formatToParts(new Date(iso))
  const get = (type: Intl.DateTimeFormatPartTypes): string =>
    parts.find((part) => part.type === type)?.value ?? ''
  return {
    month: get('month'),
    day: get('day'),
    weekday: get('weekday'),
    time: `${get('hour')}:${get('minute')}`,
  }
}

/** 이용 일시: `12/5 (금) 21:00 – 23:00` */
export function formatSlotPeriod(startAt: string, endAt: string): string {
  const start = toSeoulParts(startAt)
  const end = toSeoulParts(endAt)
  return `${start.month}/${start.day} (${start.weekday}) ${start.time} – ${end.time}`
}

/** 월/일 시각: `12/5 20:00` */
export function formatMonthDayTime(iso: string): string {
  const { month, day, time } = toSeoulParts(iso)
  return `${month}/${day} ${time}`
}

/** 금액: `6,000원`, 무료는 `0원` */
export function formatPrice(amount: number): string {
  return `${amount.toLocaleString('ko-KR')}원`
}

const SEOUL_YEAR_MONTH = new Intl.DateTimeFormat('en-US', {
  timeZone: 'Asia/Seoul',
  year: 'numeric',
  month: 'numeric',
})

/** 월 묶음 키(서울 시간 년-월): `2026-11`. 같은 키끼리 한 묶음이다 */
export function toMonthKey(iso: string): string {
  const parts = SEOUL_YEAR_MONTH.formatToParts(new Date(iso))
  const get = (type: Intl.DateTimeFormatPartTypes): string =>
    parts.find((part) => part.type === type)?.value ?? ''
  return `${get('year')}-${get('month')}`
}

/** 월 묶음 제목: `11월` */
export function formatMonth(iso: string): string {
  return `${toSeoulParts(iso).month}월`
}

const KOREAN_NAME_OF_THREE = /^[가-힣]{3}$/

/** 화면에 부르는 이름. 한글 세 글자면 성을 뺀다 (김민수 → 민수). "님"은 쓰는 쪽에서 붙인다 */
export function toDisplayName(name: string): string {
  return KOREAN_NAME_OF_THREE.test(name) ? name.slice(1) : name
}
