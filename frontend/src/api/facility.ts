import { http, unwrap } from './client'
import type {
  ApiResponse,
  FacilityDetailResponse,
  FacilityListResponse,
  FacilitySearchParams,
  FacilitySlotListResponse,
  FacilitySlotParams,
  RuleAnswerResponse,
} from './types'

/** GET /api/facilities — 시설 검색. 빈 값과 available=false·favorite=false는 보내지 않고, 좌표는 둘 다 있을 때만 보낸다 */
export function searchFacilities(params: FacilitySearchParams): Promise<FacilityListResponse> {
  const query: FacilitySearchParams = {}
  if (params.q) query.q = params.q
  if (params.sport) query.sport = params.sport
  if (params.date) query.date = params.date
  if (params.available) query.available = true
  if (params.timeFrom) query.timeFrom = params.timeFrom
  if (params.timeTo) query.timeTo = params.timeTo
  if (params.radiusKm !== undefined) query.radiusKm = params.radiusKm
  if (params.favorite) query.favorite = true
  if (params.lat !== undefined && params.lng !== undefined) {
    query.lat = params.lat
    query.lng = params.lng
  }
  return unwrap(http.get<ApiResponse<FacilityListResponse>>('/facilities', { params: query }))
}

/** GET /api/facilities/{facilityId} — 시설 상세 · 시설 정보. 없거나 숨긴 시설이면 404 NOT_FOUND */
export function getFacility(facilityId: number): Promise<FacilityDetailResponse> {
  return unwrap(http.get<ApiResponse<FacilityDetailResponse>>(`/facilities/${facilityId}`))
}

/** GET /api/facilities/{facilityId}/slots — 슬롯 목록. 빈 값은 보내지 않아 서버 기본(첫 번째 공간, 오늘)을 쓴다 */
export function getFacilitySlots(
  facilityId: number,
  params: FacilitySlotParams,
): Promise<FacilitySlotListResponse> {
  const query: FacilitySlotParams = {}
  if (params.spaceId !== undefined) query.spaceId = params.spaceId
  if (params.date) query.date = params.date
  return unwrap(
    http.get<ApiResponse<FacilitySlotListResponse>>(`/facilities/${facilityId}/slots`, {
      params: query,
    }),
  )
}

/** 서버의 LLM 제한(15초)이 공통 timeout(10초)보다 길어서 이 요청만 늘린다 */
const RULE_ASK_TIMEOUT_MS = 30_000

/** POST /api/facilities/{facilityId}/rules/ask — 이용 규정 Q&A. 로그인 필요, question은 앞뒤 공백을 뺀 1~200자 */
export function askFacilityRule(facilityId: number, question: string): Promise<RuleAnswerResponse> {
  return unwrap(
    http.post<ApiResponse<RuleAnswerResponse>>(
      `/facilities/${facilityId}/rules/ask`,
      { question },
      { timeout: RULE_ASK_TIMEOUT_MS },
    ),
  )
}
