import { http, unwrap } from './client'
import type { ApiResponse, FacilityListResponse, FacilitySearchParams } from './types'

/** GET /api/facilities — 시설 검색. 빈 값은 보내지 않는다. date는 보내지 않아 서버 기본(오늘)을 쓴다 */
export function searchFacilities(params: FacilitySearchParams): Promise<FacilityListResponse> {
  const query: FacilitySearchParams = {}
  if (params.q) query.q = params.q
  if (params.sport) query.sport = params.sport
  return unwrap(http.get<ApiResponse<FacilityListResponse>>('/facilities', { params: query }))
}
