/**
 * API 공통 타입. 필드 이름은 docs/api-spec.md와 같게 유지한다.
 * 모든 응답은 ApiResponse<T>로 감싸져 온다. 성공 여부는 HTTP 상태 코드로 판단한다.
 */
export interface ApiResponse<T> {
  code: string
  message: string | null
  data: T
}

/** docs/api-spec.md 10. 오류 코드 */
export type ErrorCode =
  | 'UNAUTHORIZED'
  | 'LOGIN_FAILED'
  | 'FORBIDDEN'
  | 'NOT_FOUND'
  | 'INVALID_INPUT'
  | 'EMAIL_DUPLICATE'
  | 'SLOT_FULL'
  | 'DAILY_LIMIT_EXCEEDED'
  | 'SLOT_AVAILABLE'
  | 'WAITLIST_DUPLICATE'
  | 'WAITLIST_LIMIT_EXCEEDED'
  | 'PAYMENT_IN_PROGRESS'
  | 'PAYMENT_EXPIRED'
  | 'INVALID_STATE'
  | 'CANCEL_DEADLINE_PASSED'
  | 'INTERNAL_ERROR'

export interface FieldError {
  field: string
  message: string
}

/** 서버가 내려준 오류. message는 화면에 그대로 보여 준다. */
export class ApiError extends Error {
  readonly status: number
  readonly code: ErrorCode
  readonly data: unknown

  constructor(status: number, code: ErrorCode, message: string, data: unknown) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.data = data
  }
}

export type ReservationStatus = 'HELD' | 'CONFIRMED' | 'CANCELLED' | 'EXPIRED'
export type WaitlistStatus =
  'WAITING' | 'OFFERED' | 'ASSIGNED' | 'OFFER_EXPIRED' | 'SKIPPED_LIMIT' | 'CANCELLED'

export type ReservationType = 'NORMAL' | 'SUCCESSION'
export type PaymentStatus = 'REQUESTED' | 'PENDING' | 'APPROVED' | 'FAILED' | 'REFUNDED'
export type NotificationType = 'OFFERED' | 'OFFER_EXPIRED' | 'HANDED_OVER' | 'REFUNDED'
export type CloseReason = 'USER_CANCEL' | 'TIMEOUT' | 'ABANDONED'
/** 확정 예약 취소 뒤 자리가 갈 곳. 대기가 있으면 WAITLIST, 없으면 OPEN (실제 배정은 비동기) */
export type HandOver = 'WAITLIST' | 'OPEN'

export interface ServerTimeResponse {
  serverTime: string
}

/** GET /api/me (docs/api-spec.md 3번) */
export interface MeResponse {
  userId: number
  email: string
  name: string
  notifyOptIn: boolean
  isDemo: boolean
}

/** PATCH /api/me 요청 (docs/api-spec.md 3번). 바꿀 수 있는 값은 알림 수신 동의 하나. 응답은 MeResponse */
export interface MeUpdateRequest {
  notifyOptIn: boolean
}

/** POST /api/auth/signup 요청 (docs/api-spec.md 3번) */
export interface SignupRequest {
  email: string
  password: string
  passwordConfirm: string
  name: string
  termsAgreed: boolean
  notifyOptIn: boolean
}

/** POST /api/auth/signup 201. 가입과 함께 로그인 세션이 생긴다 */
export interface SignupResponse {
  userId: number
  email: string
  name: string
}

/** POST /api/auth/login 요청 (docs/api-spec.md 3번) */
export interface LoginRequest {
  email: string
  password: string
}

/** POST /api/auth/login 200. 실패는 401 LOGIN_FAILED 하나뿐이다 */
export interface LoginResponse {
  userId: number
  name: string
}

/** GET /api/demo/users의 항목 (docs/api-spec.md 3번, demo profile) */
export interface DemoUser {
  userId: number
  name: string
  email: string
}

/** GET /api/demo/users 200 */
export interface DemoUsersResponse {
  items: DemoUser[]
}

/** POST /api/demo/login/{userId} 200. 비밀번호 없이 그 사용자로 세션을 바꾼다 */
export interface DemoLoginResponse {
  userId: number
  name: string
}

/** 400 INVALID_INPUT의 data (docs/api-spec.md 1번 입력 오류) */
export interface InvalidInputData {
  fields: FieldError[]
}

/** 예약 응답의 slot (docs/api-spec.md 6번) */
export interface ReservationSlot {
  slotId: number
  facilityId: number
  facilityName: string
  spaceName: string
  startAt: string
  endAt: string
  /** 원 단위. 무료는 0 */
  price: number
}

/** GET /api/me/reservations/{reservationId} (docs/api-spec.md 6번) */
export interface MyReservationDetailResponse {
  reservationId: number
  reservationNo: string
  type: ReservationType
  status: ReservationStatus
  holderName: string
  slot: ReservationSlot
  /** 무료 일반 예약은 null */
  expiresAt: string | null
  confirmedAt: string | null
  /** 취소할 수 없는 상태에도 온다 */
  cancelDeadline: string
  /** CONFIRMED이고 취소 마감 전일 때만 true. 판단은 서버가 한다 */
  cancellable: boolean
  closedAt: string | null
  closeReason: CloseReason | null
  /** 결제가 없으면(무료) null. amount는 실제 결제 금액 */
  latestPayment: { paymentId: number; status: PaymentStatus; amount: number } | null
  /** 승계 예약의 원래 대기. NORMAL이면 null */
  waitlist: { waitlistId: number; status: WaitlistStatus } | null
}

/** GET /api/me/reservations의 tab 값 (docs/api-spec.md 6번) */
export type ReservationTab = 'upcoming' | 'past'

/** 내 예약 목록의 항목. 두 탭이 같은 모양이다 (docs/api-spec.md 6번) */
export interface MyReservationListItem {
  reservationId: number
  reservationNo: string
  type: ReservationType
  status: ReservationStatus
  /** 무료 일반 예약은 null. 확정 뒤에도 기록으로 남아 있어 HELD일 때만 기한으로 쓴다 */
  expiresAt: string | null
  slot: ReservationSlot
  /** 결제가 없으면 null */
  latestPaymentStatus: PaymentStatus | null
  closeReason: CloseReason | null
  refunded: boolean
  /** 환불이 없으면 null (0원 환불과 구분) */
  refundAmount: number | null
}

/** GET /api/me/reservations?tab=upcoming|past. counts는 고른 탭과 관계없이 두 탭 모두 온다 */
export interface MyReservationListResponse {
  counts: { upcoming: number; past: number }
  items: MyReservationListItem[]
}

/** 홈 결제 필요 카드의 항목. HELD만 온다 (docs/api-spec.md 6번 GET /api/me/reservations/active) */
export interface ActiveReservationItem {
  reservationId: number
  type: ReservationType
  /** 무료 일반 예약은 null */
  expiresAt: string | null
  slot: ReservationSlot
  /** 결제할 금액(원). 슬롯 가격이다 */
  amount: number
  /** 결제가 없으면 null */
  latestPaymentStatus: PaymentStatus | null
}

/** GET /api/me/reservations/active 200. 결제가 필요한 예약이 없으면 items가 빈 배열이다 */
export interface ActiveReservationListResponse {
  items: ActiveReservationItem[]
}

/**
 * POST /api/reservations 201·200 (docs/api-spec.md 5번). 유료는 HELD, 무료는 CONFIRMED·expiresAt null·amount 0.
 * 200은 이 슬롯에 이미 진행 중인 내 예약을 그대로 돌려준 것이라 모양이 같다
 */
export interface ReservationResponse {
  reservationId: number
  reservationNo: string
  type: ReservationType
  status: ReservationStatus
  expiresAt: string | null
  /** 원 단위. 무료는 0 */
  amount: number
}

/** POST /api/reservations 409 SLOT_FULL의 data. 지금 이 슬롯의 대기 인원 */
export interface SlotFullData {
  waitingCount: number
}

/** POST /api/reservations/{reservationId}/cancel (docs/api-spec.md 5번) */
export interface CancelReservationResponse {
  reservationId: number
  status: ReservationStatus
  handOver: HandOver
  /** 환불한 승인 결제 금액(원). 승인 결제가 없었으면(무료) 0 */
  refundAmount: number
}

/** POST /api/reservations/{reservationId}/abandon 200 (docs/api-spec.md 5번). 포기하면 EXPIRED·ABANDONED */
export interface AbandonReservationResponse {
  reservationId: number
  status: ReservationStatus
  closeReason: CloseReason
}

/** 테스트 결제 시나리오 (docs/api-spec.md 5번). 결제창에서 사용자가 고른다 */
export type PaymentScenario = 'APPROVE' | 'FAIL' | 'DELAY'

/** POST /api/reservations/{reservationId}/payments 요청. idempotencyKey는 결제창을 열 때 만든 UUID */
export interface CreatePaymentRequest {
  scenario: PaymentScenario
  idempotencyKey: string
}

/**
 * POST /api/reservations/{reservationId}/payments 200·202 (docs/api-spec.md 5번).
 * APPROVE 200: APPROVED·CONFIRMED, FAIL 200: FAILED·HELD, DELAY 202: PENDING·HELD.
 * expiresAt은 예약이 HELD일 때만 온다 (서버가 null 필드를 빼고 보낸다)
 */
export interface PaymentResponse {
  paymentId: number
  status: PaymentStatus
  reservationStatus: ReservationStatus
  expiresAt?: string
}

/**
 * GET /api/payments/{paymentId} 200 (docs/api-spec.md 5번). PAY-c가 결과를 기다릴 때 2초마다 조회한다.
 * respondedAt·refundedAt·refundReason은 아직 없으면 null이다 (refundReason: 늦은 승인 자동 환불이면 LATE_APPROVAL)
 */
export interface PaymentDetailResponse {
  paymentId: number
  reservationId: number
  scenario: PaymentScenario
  status: PaymentStatus
  amount: number
  requestedAt: string
  respondedAt: string | null
  refundedAt: string | null
  refundReason: string | null
  reservationStatus: ReservationStatus
}

/** 결제 409 PAYMENT_EXPIRED의 data. SUCCESSION이면 승계 문구 (PAY-e / PAY-h) */
export interface PaymentExpiredData {
  type: ReservationType
}

/** 결제 409 PAYMENT_IN_PROGRESS의 data. 결과를 기다리는 결제 */
export interface PaymentInProgressData {
  paymentId: number
}

/** GET /api/me/notifications (docs/api-spec.md 8번) */
export interface Notification {
  notificationId: number
  type: NotificationType
  title: string
  body: string
  reservationId: number | null
  read: boolean
  createdAt: string
}

export interface NotificationListResponse {
  unreadCount: number
  items: Notification[]
}

/** POST /api/slots/{slotId}/waitlist 201 (docs/api-spec.md 7번). rank는 내 순번, ahead는 내 앞 인원 */
export interface WaitlistResponse {
  waitlistId: number
  status: 'WAITING'
  rank: number
  ahead: number
}

/** GET /api/me/waitlists의 항목 (docs/api-spec.md 7번). 해당하지 않는 필드도 null로 온다 */
export type MyWaitlistItem = { waitlistId: number; slot: ReservationSlot } & (
  | { status: 'WAITING'; reservationId: null; expiresAt: null; rank: number; ahead: number }
  | { status: 'OFFERED'; reservationId: number; expiresAt: string; rank: null; ahead: null }
)

export interface MyWaitlistListResponse {
  /** WAITING·OFFERED 수 */
  activeCount: number
  limit: number
  items: MyWaitlistItem[]
}

/** GET /api/facilities 요청 파라미터 (docs/api-spec.md 4번). sort는 아직 보내지 않는다 */
export interface FacilitySearchParams {
  /** 시설 이름·자치구·종목 검색어 */
  q?: string
  /** 종목 (`space.sport` 원본, 예: 테니스장) */
  sport?: string
  /** yyyy-MM-dd. 없으면 서버 기본(오늘) */
  date?: string
  /** true면 그 날짜에 예약 가능한 슬롯이 있는 시설만 */
  available?: boolean
  /** "HH:mm". 이 시간대 슬롯만 요약에 센다 */
  timeFrom?: string
  timeTo?: string
  /** 거리 필터(km) */
  radiusKm?: number
  /** true면 내 즐겨찾기만 (로그인 필요) */
  favorite?: boolean
  /** 내 위치. 둘 다 있어야 하고, 없으면 서버 기본 좌표로 거리를 계산한다 */
  lat?: number
  lng?: number
}

/** 시설 검색 항목 (docs/api-spec.md 4번). */
export interface FacilitySummary {
  facilityId: number
  name: string
  areaName: string
  sports: string[]
  lat: number
  lng: number
  /** 보낸 좌표(없으면 서버 기본 좌표)에서의 거리(km) */
  distanceKm: number
  /** 고른 날짜(기본 오늘)에 예약 가능한 슬롯 수 */
  availableSlotCount: number
  /** 고른 날짜 슬롯들의 활성 대기 합 */
  waitingCount: number
  favorite: boolean
  /** 대표 사진 경로. 없으면 null */
  imageUrl: string | null
}

/** GET /api/facilities 200. count는 items 수다 */
export interface FacilityListResponse {
  count: number
  items: FacilitySummary[]
}

/** 시설의 예약 공간 (docs/api-spec.md 4번 시설 상세 spaces). spaceNo 순으로 온다 */
export interface FacilitySpace {
  spaceId: number
  spaceNo: number
  name: string
  /** 종목 (`space.sport` 원본, 예: 테니스장) */
  sport: string
}

/** 시설 정보 (`facility.info_json` 그대로). 값이 없는 항목은 키째 빠지고 화면은 그 행을 숨긴다 */
export interface FacilityInfo {
  hours?: { season: string; dayType: string; open: string; close: string }[]
  fees?: { label: string; amount: number }[]
  feeNote?: string
  facilityStatus?: string
  reservationOpen?: string
}

/** 취소 정책 (앱 정책값). refund는 지금 항상 FULL이다 */
export interface CancelPolicy {
  hoursBefore: number
  refund: string
}

/** GET /api/facilities/{facilityId} 200 (docs/api-spec.md 4번). 값이 없을 수 있는 필드는 키를 두고 null로 온다 */
export interface FacilityDetailResponse {
  facilityId: number
  name: string
  areaName: string
  /** "구 + 시설명" */
  displayAddress: string
  lat: number
  lng: number
  /** 거리 계산(#34) 전에는 null */
  distanceKm: number | null
  phone: string | null
  /** 상대 경로(예: /images/facility/12.jpg). 사진이 없으면 null */
  imageUrl: string | null
  payType: 'PAID' | 'FREE'
  targetInfo: string | null
  /** "HH:mm". 오늘 슬롯이 없으면 open·close·minPrice 셋 다 null */
  todayOpenTime: string | null
  /** "HH:mm". 다음 날 00:00에 끝나면 "24:00" */
  todayCloseTime: string | null
  minPrice: number | null
  favorite: boolean
  spaces: FacilitySpace[]
  info: FacilityInfo
  cancelPolicy: CancelPolicy
  sourceUrl: string | null
  /** 날짜만 (yyyy-MM-dd) */
  sourceUpdatedAt: string
}

/** 슬롯 상태 5종. 서버가 계산한다 (docs/api-spec.md 4번 슬롯 목록) */
export type SlotState = 'AVAILABLE' | 'FULL' | 'PAST' | 'MY_RESERVATION' | 'MY_WAITLIST'

/** 슬롯 목록의 항목. my*는 그 state일 때만 값이 있고 아니면 null. myRank·myAhead는 대기가 WAITING일 때만 있다 */
export interface FacilitySlot {
  slotId: number
  startAt: string
  endAt: string
  /** 원 단위. 무료는 0 */
  price: number
  state: SlotState
  /** 이 슬롯의 WAITING 대기 수 (adr/33) */
  waitingCount: number
  myReservationId: number | null
  myWaitlistId: number | null
  myRank: number | null
  myAhead: number | null
}

/** GET /api/facilities/{facilityId}/slots 200. spaceId·date는 서버가 실제로 고른 값이다 */
export interface FacilitySlotListResponse {
  facilityId: number
  /** 파라미터가 없고 ACTIVE 공간도 없으면 null (items는 빈 목록) */
  spaceId: number | null
  /** yyyy-MM-dd */
  date: string
  items: FacilitySlot[]
}

/** GET /api/facilities/{facilityId}/slots 요청 파라미터. 없으면 서버 기본(첫 번째 공간, 오늘)을 쓴다 */
export interface FacilitySlotParams {
  spaceId?: number
  /** yyyy-MM-dd. 오늘 ~ +7일 밖이면 400 INVALID_INPUT(fields date) */
  date?: string
}

/** 답변의 근거. excerpt는 원문 인용이라 줄바꿈·탭이 섞여 올 수 있다 */
export interface RuleSource {
  title: string
  excerpt: string
}

/** POST /api/facilities/{facilityId}/rules/ask 200 (docs/api-spec.md 9번). answered로 갈라진다 */
export type RuleAnswerResponse =
  | { answered: true; answer: string; sources: RuleSource[] }
  /** 근거를 못 찾은 경우. phone은 전화번호가 없으면 null */
  | { answered: false; answer: null; sources: []; phone: string | null }

/** 직전 대화 한 줄 (POST /api/ai/chat history) */
export interface AiChatTurn {
  role: 'user' | 'assistant'
  /** 500자 이하 */
  content: string
}

export interface AiChatRequest {
  message: string
  facilityId?: number
  lat?: number
  lng?: number
  history: AiChatTurn[]
}

export interface AiChatSearch {
  /** yyyy-MM-dd */
  date: string
  place: string | null
  sport: string | null
  timeFrom: string | null
  timeTo: string | null
}

/** POST /api/ai/chat 200 (docs/api-spec.md 9번). type으로 갈라진다 */
export type AiChatResponse =
  | { type: 'FACILITIES'; message: string; search: AiChatSearch; items: FacilitySummary[] }
  | {
      type: 'RULE'
      message: string
      facility: { facilityId: number; name: string }
      rule: RuleAnswerResponse
    }
  | { type: 'NOTICE'; message: string; search: AiChatSearch | null; choices: string[] }
