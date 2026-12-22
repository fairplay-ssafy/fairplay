import axios, { AxiosError, type AxiosResponse } from 'axios'

import { ApiError, type ApiResponse, type ErrorCode } from './types'

declare module 'axios' {
  interface AxiosRequestConfig {
    /** true면 401 UNAUTHORIZED여도 로그인 화면으로 보내지 않는다. 로그인 여부를 묻는 getMe와 공개 화면인 홈의 결제 필요 카드 조회(getMyActiveReservations)가 쓴다. */
    skipUnauthorizedHandler?: boolean
  }
}

/** 서버 시각 - 기기 시각 (ms). 타이머 보정에 쓴다 (useCountdown). */
let serverTimeOffsetMs = 0

export function getServerTimeOffsetMs(): number {
  return serverTimeOffsetMs
}

let unauthorizedHandler: (() => void) | null = null

/** 세션이 없을 때(401 UNAUTHORIZED) 할 일. api가 router를 import하지 않도록 main.ts에서 등록한다. */
export function setUnauthorizedHandler(handler: () => void): void {
  unauthorizedHandler = handler
}

/** axios 인스턴스는 이것 하나만 쓴다. 컴포넌트에서 axios를 직접 부르지 않는다. */
export const http = axios.create({
  baseURL: '/api',
  withCredentials: true, // 세션 쿠키
  timeout: 10_000,
})

http.interceptors.response.use(
  (response: AxiosResponse) => {
    const serverTime = response.headers['x-server-time']
    if (typeof serverTime === 'string') {
      serverTimeOffsetMs = new Date(serverTime).getTime() - Date.now()
    }
    return response
  },
  (error: AxiosError<ApiResponse<unknown>>) => {
    const body = error.response?.data
    if (error.response && body && typeof body.code === 'string') {
      // LOGIN_FAILED도 401이지만 로그인 화면이 직접 보여 줄 오류라 code까지 확인한다
      if (
        error.response.status === 401 &&
        body.code === 'UNAUTHORIZED' &&
        !error.config?.skipUnauthorizedHandler
      ) {
        unauthorizedHandler?.()
      }
      return Promise.reject(
        new ApiError(
          error.response.status,
          body.code as ErrorCode,
          body.message ?? '잠시 후 다시 시도해 주세요',
          body.data,
        ),
      )
    }
    return Promise.reject(
      new ApiError(
        error.response?.status ?? 0,
        'INTERNAL_ERROR',
        '잠시 후 다시 시도해 주세요',
        null,
      ),
    )
  },
)

/** ApiResponse<T>에서 data만 꺼낸다. api 함수는 이 헬퍼로 T를 반환한다. */
export async function unwrap<T>(request: Promise<AxiosResponse<ApiResponse<T>>>): Promise<T> {
  const response = await request
  return response.data.data
}
