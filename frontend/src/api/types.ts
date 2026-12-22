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

/** POST /api/reservations/{reservationId}/cancel (docs/api-spec.md 5번) */
export interface CancelReservationResponse {
  reservationId: number
  status: ReservationStatus
  handOver: HandOver
  /** 환불한 승인 결제 금액(원). 승인 결제가 없었으면(무료) 0 */
  refundAmount: number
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

/** GET /api/facilities 요청 파라미터 (docs/api-spec.md 4번). 지금은 검색어와 종목만 보낸다 */
export interface FacilitySearchParams {
  /** 시설 이름·자치구·종목 검색어 */
  q?: string
  /** 종목 (`space.sport` 원본, 예: 테니스장) */
  sport?: string
}

/** 시설 검색 항목 (docs/api-spec.md 4번). distanceKm는 거리 계산(#34)에서 추가한다 */
export interface FacilitySummary {
  facilityId: number
  name: string
  areaName: string
  sports: string[]
  lat: number
  lng: number
  /** 고른 날짜(기본 오늘)에 예약 가능한 슬롯 수 */
  availableSlotCount: number
  /** 고른 날짜 슬롯들의 활성 대기 합 */
  waitingCount: number
  favorite: boolean
}

/** GET /api/facilities 200. count는 items 수다 */
export interface FacilityListResponse {
  count: number
  items: FacilitySummary[]
}
