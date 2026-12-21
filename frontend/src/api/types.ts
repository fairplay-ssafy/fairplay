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
